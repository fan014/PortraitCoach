package com.portraitcoach.app

import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BusinessSearchTest {
    @Test fun independentInstallationsAndStableRestart() {
        var stored: String? = null
        val first = installationSecret(null) { stored = it }
        assertTrue(first.matches(Regex("guest_[0-9a-f]{64}")))
        assertEquals(first, installationSecret(stored) { fail("unexpected rotation") })
        assertNotEquals(first, installationSecret(null) {})
        assertNotEquals(first, installationSecret("bad") {})
    }

    class Memory : SearchCheckpoint {
        val values = mutableMapOf<String, String>()
        override fun get(name: String) = values[name]
        override fun put(name: String, value: String?) { if (value == null) values.remove(name) else values[name] = value }
    }
    val input = TravelSearchRequest("乌镇两日", "自然")
    fun response(body: String, status: Int = 200) = ApiResponse(status, body)
    val empty = """{"outcome":"empty","groups":[],"sources":[],"next_cursor":null}"""
    class Fake(val block: suspend (String, String, String?, String?) -> ApiResponse) : BusinessTransport {
        override suspend fun request(method: String, url: String, token: String, key: String?, body: String?): ApiResponse {
            return if (url.endsWith("/sessions")) ApiResponse(201,"""{"access_token":"session"}""") else block(method,url,key,body)
        }
    }
    @Test fun returningToResultsResumesJobWithoutPostingAgain() = runBlocking {
        val memory = Memory(); var creates = 0
        val http = Fake { _, url, _, body ->
            when {
                url.endsWith("/search-jobs") -> { creates++; assertEquals("乌镇两日", JSONObject(body!!).getString("itinerary_text")); response("""{"job_id":"one"}""",202) }
                url.endsWith("/jobs/one") -> response("""{"status":"succeeded"}""")
                else -> response(empty)
            }
        }
        BusinessSearchRepository("https://api.example", "pilot", memory, http).search(input)
        BusinessSearchRepository("https://api.example", "pilot", memory, http).search(input)
        assertEquals(1, creates)
    }
    @Test fun uncertainSubmissionReusesIdempotencyKey() = runBlocking {
        val keys = mutableListOf<String?>(); var fail = true
        val repo = BusinessSearchRepository("https://api.example", "pilot", Memory(), Fake { _, url, key, _ ->
            when {
                url.endsWith("/search-jobs") -> { keys += key; if (fail) { fail=false; throw java.io.IOException("timeout") }; response("""{"job_id":"one"}""") }
                url.endsWith("/jobs/one") -> response("""{"status":"succeeded"}""")
                else -> response(empty)
            }
        })
        assertTrue(runCatching { repo.search(input) }.isFailure)
        repo.search(input)
        assertEquals(keys[0], keys[1])
    }
    @Test fun explicitNewSearchCreatesDifferentOperation() = runBlocking {
        val memory = Memory()
        val repo = BusinessSearchRepository("https://api.example", "pilot", memory, Fake { _,_,_,_ -> throw java.io.IOException() })
        runCatching { repo.search(input) }; val first = memory.get("operation")
        repo.newSearch(); runCatching { repo.search(input) }
        assertNotEquals(first, memory.get("operation"))
    }
    @Test fun pollingUsesBackoffAndStopsOnCancellation() = runBlocking {
        val waits = mutableListOf<Long>()
        val repo = BusinessSearchRepository("https://api.example", "pilot", Memory(), Fake { _, url, _, _ ->
            if (url.endsWith("/search-jobs")) response("""{"job_id":"one"}""") else response("""{"status":"running"}""")
        }, pause = { waits += it; if(waits.size == 3) throw CancellationException() })
        try { repo.search(input); fail() } catch (_: CancellationException) { }
        assertEquals(listOf(1000L,2000L,4000L), waits)
    }
    @Test fun linkOnlyCandidateCannotCreateReference() = runBlocking {
        var calls = 0
        val repo = BusinessSearchRepository("https://api.example", "pilot", Memory(), Fake { _,_,_,_ -> calls++; error("must not call") })
        val candidate = TravelCandidate("id", "title", remote=RemoteCandidate("https://source.example",null,"provider","unknown",false,true,false))
        assertTrue(runCatching { repo.reference(candidate) }.isFailure); assertEquals(0,calls)
    }
    @Test fun expiredResultIsNotEmptySuccess() = runBlocking {
        val memory = Memory(); memory.put("operation",null)
        val repo=BusinessSearchRepository("https://api.example","pilot",memory,Fake { _,url,_,_ ->
            if(url.endsWith("/search-jobs")) response("""{"job_id":"one"}""") else response("""{"code":"RESULT_EXPIRED"}""",410)
        })
        val error=runCatching { repo.search(input) }.exceptionOrNull() as BusinessApiError
        assertEquals(410,error.status)
    }
    @Test fun rejectsExternalCleartextAndUrlCredentials() {
        assertTrue(runCatching { safeServiceUrl("http://api.example") }.isFailure)
        assertTrue(runCatching { safeServiceUrl("https://token@api.example") }.isFailure)
        assertEquals("127.0.0.1",safeServiceUrl("http://127.0.0.1:8080").host)
    }
    @Test fun paginationMergesGroupsAndDeduplicatesImages() = runBlocking {
        var pages=0
        val candidate="""{"image_id":"image","title":"photo","source_url":"https://source.example","thumbnail_url":null,"provider_id":"p","location_match":"unknown","rights":{"status":"verified","download_allowed":true,"derivation_allowed":true}}"""
        val repo=BusinessSearchRepository("https://api.example","pilot",Memory(),Fake { _,url,_,_ ->
            when {
                url.endsWith("/search-jobs") -> response("""{"job_id":"one"}""")
                url.endsWith("/jobs/one") -> response("""{"status":"succeeded"}""")
                else -> { pages++; response("""{"outcome":"partial","sources":[],"next_cursor":${if(pages==1) "\"next\"" else "null"},"groups":[{"group_id":"g","place":"乌镇","scene":null,"items":[$candidate]}]}""") }
            }
        })
        val result=repo.search(input)
        assertEquals(2,pages);assertEquals(1,result.groups.single().items.size)
        assertTrue(result.groups.single().items.single().remote!!.process)
    }
    @Test fun refreshesReferenceAndRejectsRevokedRights() = runBlocking {
        val methods=mutableListOf<String>()
        val repo=BusinessSearchRepository("https://api.example","pilot",Memory(),Fake { method,_,_,_ ->
            methods+=method
            if(method=="POST") response("""{"reference_id":"ref"}""")
            else response("""{"rights":{"status":"revoked","download_allowed":true,"derivation_allowed":true},"media":null}""")
        })
        val candidate=TravelCandidate("id","title",remote=RemoteCandidate("https://source.example",null,"p","matched",true,true,true))
        assertTrue(runCatching { repo.reference(candidate) }.isFailure)
        assertEquals(listOf("POST","GET"),methods)
    }
    @Test fun unauthorizedRefreshesSessionOnceAndRetainsOperation() = runBlocking {
        var sessions=0; var submits=0; val keys=mutableListOf<String?>()
        val transport=object : BusinessTransport {
            override suspend fun request(method:String,url:String,token:String,key:String?,body:String?):ApiResponse {
                return when {
                    url.endsWith("/sessions") -> { sessions++; response("""{"access_token":"token$sessions"}""") }
                    url.endsWith("/search-jobs") -> { submits++;keys+=key; if(submits==1) response("{}",401) else response("""{"job_id":"job"}""") }
                    url.endsWith("/jobs/job") -> response("""{"status":"succeeded"}""")
                    else -> response(empty)
                }
            }
        }
        BusinessSearchRepository("https://api.example","pilot",Memory(),transport).search(input)
        assertEquals(2,sessions);assertEquals(keys.first(),keys.last())
    }
    @Test fun actualHttpTransportExchangesSessionAndUsesContractRoutes() = runBlocking {
        val server=java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val calls=mutableListOf<Pair<String,String?>>()
        val serverFailure=java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val worker=kotlin.concurrent.thread(isDaemon=true) { try { repeat(4) { server.accept().use { socket ->
            socket.soTimeout=5000
            val input=socket.getInputStream().buffered()
            fun line():String = buildString {
                while(true) { val byte=input.read(); if(byte<0 || byte==10) break; if(byte!=13) append(byte.toChar()) }
            }
            val path=line().split(" ")[1]
            val headers=mutableMapOf<String,String>()
            while(true) { val header=line(); if(header.isEmpty()) break; headers[header.substringBefore(':').lowercase()]=header.substringAfter(':').trim() }
            repeat(headers["content-length"]?.toInt() ?: 0) { input.read() }
            calls+=path to headers["authorization"]
            val body=when {
                path=="/v1/sessions" -> """{"access_token":"session"}"""
                path=="/v1/search-jobs" -> """{"job_id":"job"}"""
                path=="/v1/jobs/job" -> """{"status":"succeeded"}"""
                else -> empty
            }.toByteArray(Charsets.UTF_8)
            val output=socket.getOutputStream()
            output.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
            output.write(body);output.flush()
        } } } catch(e:Throwable) { serverFailure.set(e) } }
        try {
            val repo=BusinessSearchRepository("http://127.0.0.1:${server.localPort}","pilot",Memory())
            assertTrue(repo.search(input).groups.isEmpty())
            assertEquals("Bearer pilot",calls.first().second)
            assertTrue(calls.drop(1).all { it.second=="Bearer session" })
            assertEquals(4,calls.size)
        } finally { server.close();worker.join(5000) }
        assertNull(serverFailure.get())
    }

    @Test fun inspirationUsesOurBackendRelayAndParsesPreviewUrl() = runBlocking {
        var requestedBody: String? = null
        val repo = BusinessSearchRepository("https://api.example", "pilot", Memory(), Fake { _, url, _, body ->
            if (url.endsWith("/v1/inspiration/search")) {
                requestedBody = body
                assertTrue(url.startsWith("https://api.example/v1/inspiration/search"))
                response("""{"outcome":"full","items":[{"id":"x1","platform":"xiaohongshu","platform_label":"小红书","title":"乌镇西栅 拍照","source_url":"https://www.xiaohongshu.com/explore/63b12814000000001f0010ca","preview_url":"https://60.205.244.91/v1/inspiration/preview?ticket=abc","author":null,"author_display":"见原帖","width":720,"height":960,"review_only":true,"training_allowed":false}],"sources":[{"platform":"xiaohongshu","platform_label":"小红书","status":"ok","result_count":1,"cached":false}]}""")
            } else error("unexpected backend request: $url")
        })
        val result = repo.inspiration("乌镇西栅 全身")
        assertEquals("乌镇西栅 全身", JSONObject(requestedBody!!).getString("keyword"))
        assertEquals(1, result.items.size)
        assertEquals("https://60.205.244.91/v1/inspiration/preview?ticket=abc", result.items.single().previewUrl)
        assertEquals("来源：小红书 · 作者：见原帖", result.items.single().attributionLine)
    }
}
