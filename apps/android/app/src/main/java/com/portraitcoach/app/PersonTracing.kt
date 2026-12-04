package com.portraitcoach.app

import kotlin.math.*

data class PersonLine(val points: List<GuidePoint>, val closed: Boolean = false, val detail: Boolean = false) {
    init { require(points.size in 2..4096 && points.all { it.x in 0f..1f && it.y in 0f..1f }) }
    fun mapped(convert: (GuidePoint) -> GuidePoint) = copy(points=points.map(convert))
    fun cropped(left: Float, top: Float, right: Float, bottom: Float): List<PersonLine> {
        fun inside(p: GuidePoint) = p.x in left..right && p.y in top..bottom
        fun convert(p: GuidePoint) = GuidePoint(((p.x-left)/(right-left)).coerceIn(0f,1f), ((p.y-top)/(bottom-top)).coerceIn(0f,1f))
        if (points.all(::inside)) return listOf(mapped(::convert))
        val output=mutableListOf<PersonLine>()
        var run=mutableListOf<GuidePoint>()
        fun flush() { if(run.size>=2) output+=PersonLine(run.map(::convert),false,detail); run=mutableListOf() }
        val path=if(closed) points+points.first() else points
        path.zipWithNext().forEach { (a,b) ->
            var lo=0f; var hi=1f
            val dx=b.x-a.x; val dy=b.y-a.y
            var valid=true
            listOf(-dx to (a.x-left),dx to (right-a.x),-dy to (a.y-top),dy to (bottom-a.y)).forEach { (p,q) ->
                if(p==0f) { if(q<0) valid=false }
                else { val t=q/p; if(p<0) lo=max(lo,t) else hi=min(hi,t) }
            }
            if(!valid || lo>hi) flush() else {
                val start=GuidePoint(a.x+lo*dx,a.y+lo*dy)
                val end=GuidePoint(a.x+hi*dx,a.y+hi*dy)
                if(run.isNotEmpty() && hypot(run.last().x-start.x,run.last().y-start.y)>.0001f) flush()
                if(run.isEmpty()) run.add(start)
                run.add(end)
                if(hi<1) flush()
            }
        }
        flush()
        return output
    }
}

/** Pixel boundaries from a person mask; no artificial limb widths or head ellipse. */
object PersonTracing {
    fun extract(width: Int, height: Int, confidence: FloatArray, gray: FloatArray,
                anchors: List<GuidePoint>): List<PersonLine> {
        require(width>=3 && height>=3 && confidence.size==width*height && gray.size==confidence.size)
        val mask=BooleanArray(confidence.size) { confidence[it].isFinite() && confidence[it]>=.6f }
        val visited=BooleanArray(mask.size)
        var best=IntArray(0); var bestHits=0
        val anchorPixels=anchors.map { (it.y*(height-1)).roundToInt()*width+(it.x*(width-1)).roundToInt() }.toSet()
        for(seed in mask.indices) {
            if(!mask[seed] || visited[seed]) continue
            val queue=ArrayList<Int>(); queue.add(seed); visited[seed]=true
            var cursor=0; var hits=0
            while(cursor<queue.size) {
                val p=queue[cursor++]; if(p in anchorPixels) hits++
                val x=p%width; val y=p/width
                val neighbors=listOf(if(x>0) p-1 else -1,if(x+1<width) p+1 else -1,if(y>0) p-width else -1,if(y+1<height) p+width else -1)
                for(n in neighbors) if(n>=0 && mask[n] && !visited[n]) { visited[n]=true; queue.add(n) }
            }
            if(hits>bestHits || (hits==bestHits && hits>0 && queue.size>best.size)) { bestHits=hits; best=queue.toIntArray() }
        }
        if(bestHits<2 || best.size<40) return emptyList()
        val body=BooleanArray(mask.size); best.forEach { body[it]=true }
        val stride=width+1
        val edges=linkedMapOf<Int,MutableList<Int>>()
        fun edge(ax:Int,ay:Int,bx:Int,by:Int) { edges.getOrPut(ay*stride+ax) { mutableListOf() }.add(by*stride+bx) }
        for(p in best) {
            val x=p%width; val y=p/width
            if(y==0 || !body[p-width]) edge(x,y,x+1,y)
            if(x==width-1 || !body[p+1]) edge(x+1,y,x+1,y+1)
            if(y==height-1 || !body[p+width]) edge(x+1,y+1,x,y+1)
            if(x==0 || !body[p-1]) edge(x,y+1,x,y)
        }
        val outlines=mutableListOf<PersonLine>()
        while(edges.isNotEmpty()) {
            val start=edges.keys.first(); var current=start
            val points=mutableListOf<GuidePoint>()
            do {
                points.add(GuidePoint((current%stride).toFloat()/width,(current/stride).toFloat()/height))
                val next=edges[current] ?: break
                val end=next.removeAt(next.lastIndex)
                if(next.isEmpty()) edges.remove(current)
                current=end
            } while(current!=start && points.size<width*height*4)
            if(current==start && points.size>=16) {
                // Uniform averaging removes single-pixel stair steps while preserving clothing shape.
                val smooth=points.indices.map { i ->
                    val a=points[(i+points.size-1)%points.size]; val b=points[i]; val c=points[(i+1)%points.size]
                    GuidePoint((a.x+2*b.x+c.x)/4,(a.y+2*b.y+c.y)/4)
                }.filterIndexed { i,_ -> i%2==0 }
                if(smooth.size<=4096) outlines.add(PersonLine(smooth,true))
            }
        }
        // Strong interior image edges suggest seams/folds; not a semantic clothing model.
        val strong=BooleanArray(mask.size)
        for(y in 2 until height-2) for(x in 2 until width-2) {
            val p=y*width+x
            if((-2..2).any { dy -> (-2..2).any { dx -> !body[p+dy*width+dx] } }) continue
            val gx=-gray[p-width-1]+gray[p-width+1]-2*gray[p-1]+2*gray[p+1]-gray[p+width-1]+gray[p+width+1]
            val gy=-gray[p-width-1]-2*gray[p-width]-gray[p-width+1]+gray[p+width-1]+2*gray[p+width]+gray[p+width+1]
            strong[p]=hypot(gx,gy)>.65f
        }
        val details=mutableListOf<PersonLine>()
        for(seed in strong.indices) {
            if(!strong[seed]) continue
            var current=seed; val chain=mutableListOf<GuidePoint>()
            while(strong[current] && chain.size<512) {
                strong[current]=false
                chain.add(GuidePoint((current%width+.5f)/width,(current/width+.5f)/height))
                val next=listOf(-1,1,-width,width,-width-1,-width+1,width-1,width+1).map { current+it }.firstOrNull { it in strong.indices && strong[it] }
                if(next==null) break
                current=next
            }
            if(chain.size>=12) details.add(PersonLine(chain.filterIndexed { i,_ -> i%2==0 },detail=true))
        }
        return outlines.sortedByDescending { it.points.size }.take(12)+details.sortedByDescending { it.points.size }.take(36)
    }
}
