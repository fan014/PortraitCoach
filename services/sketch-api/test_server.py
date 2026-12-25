import base64
import io
import json
import os
import threading
import unittest
import urllib.error
import urllib.request
from unittest.mock import patch
from PIL import Image, ImageDraw
import server


def png(image):
    data=io.BytesIO(); image.save(data,"PNG"); return data.getvalue()


def clean_drawing():
    image=Image.new("RGB",(1024,1024),"white")
    d=ImageDraw.Draw(image)
    d.ellipse((430,110,570,260),outline="black",width=4)
    d.line([(480,260),(400,300),(350,570),(440,630),(430,900),(480,900),(515,680),(550,900),(600,900),(590,610),(640,560),(590,300),(530,260)],fill="black",width=4)
    d.line([(440,380),(465,560),(575,550)],fill="black",width=3)
    return image


class PipelineTest(unittest.TestCase):
    def test_padding_and_unpadding_preserve_original_proportion(self):
        source=Image.new("RGB",(300,600),"gray")
        received=[]
        def provider(data):
            received.append(Image.open(io.BytesIO(data)).size)
            return png(clean_drawing())
        result=server.process({"version":1,"image_base64":base64.b64encode(png(source)).decode()},provider)
        sketch=Image.open(io.BytesIO(base64.b64decode(result["sketch_base64"])))
        self.assertEqual((512,1024),sketch.size)
        self.assertEqual([(1024,1024)],received)
        self.assertTrue(result["person_lines"])
        self.assertTrue(all(0<=p["x"]<=1 and 0<=p["y"]<=1 for line in result["person_lines"] for p in line["points"]))
    def test_scene_is_part_of_model_image_and_camera_paths(self):
        drawing = clean_drawing()
        pen = ImageDraw.Draw(drawing)
        pen.line([(12, 537), (335, 600)], fill="black", width=4)
        pen.line([(660, 600), (1010, 660)], fill="black", width=4)
        pen.line([(800, 630), (800, 970)], fill="black", width=4)
        reply = json.dumps({"data": [{"b64_json": base64.b64encode(png(drawing)).decode()}]}).encode()
        with patch.dict(os.environ, {"ARK_API_KEY": "test-only-key"}, clear=True), patch.object(
                server.urllib.request, "build_opener") as factory:
            factory.return_value.open.return_value.__enter__.return_value.read.return_value = reply
            result = server.process({"version": 1, "image_base64": base64.b64encode(
                png(Image.new("RGB", (512, 512), "gray"))).decode()})
            factory.return_value.open.assert_called_once()
            prompt = json.loads(factory.return_value.open.call_args.args[0].data)["prompt"]
            self.assertIn("direct physical contact", prompt)
            self.assertIn("one to three short strokes TOTAL", prompt)
            self.assertIn("Omit all distant scenery", prompt)
            self.assertIn("points of contact", prompt)
            self.assertNotIn("draw the main scenery", prompt)
        with Image.open(io.BytesIO(base64.b64decode(result["sketch_base64"]))) as saved:
            self.assertEqual(saved.tobytes(), drawing.tobytes())
        paths = [line["points"] for line in result["person_lines"]]
        self.assertTrue(any(min(p["x"] for p in path) < .04 and max(p["x"] for p in path) > .30 for path in paths))
        self.assertTrue(any(min(p["y"] for p in path) < .66 and max(p["y"] for p in path) > .92 for path in paths))

    def test_blank_is_not_success(self):
        with self.assertRaises(ValueError): server.vectorize(Image.new("RGB",(512,512),"white"))
    def test_seedream_portrait_pipeline_restores_aspect_ratio_and_lines(self):
        """Reference PNG -> Seedream adapter -> unpadded PNG and pose paths."""
        source = Image.new("RGB", (300, 600), "gray")
        generated = png(clean_drawing())
        upstream = json.dumps({"data": [{
            "b64_json": base64.b64encode(generated).decode("ascii")
        }]}).encode("utf-8")
        with patch.dict(os.environ, {"ARK_API_KEY": "test-only-key"}, clear=True), \
                patch.object(server.urllib.request, "build_opener") as factory:
            response = factory.return_value.open.return_value.__enter__.return_value
            response.read.return_value = upstream
            result = server.process({
                "version": 1,
                "image_base64": base64.b64encode(png(source)).decode("ascii"),
            })

            factory.return_value.open.assert_called_once()
            request = factory.return_value.open.call_args.args[0]
            reference = json.loads(request.data)["image"].split(",", 1)[1]
            with Image.open(io.BytesIO(base64.b64decode(reference))) as canvas:
                self.assertEqual((1024, 1024), canvas.size)
                self.assertEqual((255, 255, 255), canvas.getpixel((0, 512)))
                self.assertEqual((128, 128, 128), canvas.getpixel((512, 512)))

        self.assertEqual(1, result["version"])
        self.assertEqual((300, 600), (result["source_width"], result["source_height"]))
        with Image.open(io.BytesIO(base64.b64decode(result["sketch_base64"]))) as sketch:
            self.assertEqual("PNG", sketch.format)
            self.assertEqual((512, 1024), sketch.size)
            self.assertEqual(png(clean_drawing().crop((256, 0, 768, 1024))), png(sketch))
        self.assertTrue(result["person_lines"])
        for line in result["person_lines"]:
            self.assertGreaterEqual(len(line["points"]), 2)
            for point in line["points"]:
                self.assertTrue(0 <= point["x"] <= 1)
                self.assertTrue(0 <= point["y"] <= 1)
    def test_filled_image_is_not_a_line_drawing(self):
        with self.assertRaises(ValueError): server.vectorize(Image.new("RGB",(512,512),"black"))
    def test_generated_size_change_is_rejected(self):
        source=base64.b64encode(png(Image.new("RGB",(100,100),"white"))).decode()
        with self.assertRaises(ValueError):
            server.process({"version":1,"image_base64":source},lambda _:png(Image.new("RGB",(100,100),"white")))
    def test_bad_image_does_not_call_provider(self):
        with self.assertRaises(ValueError):
            server.process({"version":1,"image_base64":"not-base64"},lambda _:self.fail("Provider must not run"))
    def test_closed_shape_is_traced_without_double_outline(self):
        image=Image.new("RGB",(100,100),"white")
        ImageDraw.Draw(image).ellipse((15,15,85,85),outline="black",width=3)
        paths=server.vectorize(image)
        self.assertEqual(1,len(paths))
        self.assertTrue(paths[0]["closed"])
    def test_seedream_adapter_sends_reference_image_json(self):
        class Response:
            def __enter__(self): return self
            def __exit__(self,*args): pass
            def read(self,size): return json.dumps({"data":[{"b64_json":base64.b64encode(b"result").decode()}]}).encode()
        with patch.dict(os.environ,{"ARK_API_KEY":"test-only-key"},clear=True):
            with patch.object(server.urllib.request,"build_opener") as factory:
                factory.return_value.open.return_value=Response()
                self.assertEqual(b"result",server.generate(b"image-content"))
                req=factory.return_value.open.call_args.args[0]
                self.assertEqual("https://ark.cn-beijing.volces.com/api/v3/images/generations",req.full_url)
                body=json.loads(req.data)
                self.assertEqual("doubao-seedream-5-0-flash-260915",body["model"])
                self.assertEqual("data:image/png;base64,"+base64.b64encode(b"image-content").decode(),body["image"])
                self.assertEqual(server.PROMPT,body["prompt"])
                self.assertEqual("1024x1024",body["size"])
                self.assertEqual("b64_json",body["response_format"])
                self.assertEqual("png",body["output_format"])
                self.assertFalse(body["watermark"])
                self.assertEqual("Bearer test-only-key",req.get_header("Authorization"))
                self.assertEqual("application/json",req.get_header("Content-type"))
                self.assertNotIn("n",body)
                self.assertNotIn("sequential_image_generation",body)
    def test_legacy_openai_key_is_not_used(self):
        with patch.dict(os.environ,{"AI_API_KEY":"old-key"},clear=True),patch.object(server.urllib.request,"build_opener") as factory:
            with self.assertRaises(RuntimeError): server.generate(b"image")
            factory.assert_not_called()
    def test_seedream_url_only_response_is_rejected_without_download(self):
        class Response:
            def __enter__(self): return self
            def __exit__(self,*args): pass
            def read(self,size): return b'{"data":[{"url":"https://example.com/private.png"}]}'
        with patch.dict(os.environ,{"ARK_API_KEY":"test-only-key"},clear=True),patch.object(server.urllib.request,"build_opener") as factory:
            factory.return_value.open.return_value=Response()
            with self.assertRaises(ValueError): server.generate(b"image")
            self.assertEqual(1,factory.return_value.open.call_count)
    def test_non_https_seedream_endpoint_rejected_before_request(self):
        with patch.dict(os.environ,{"ARK_API_KEY":"test-only-key","SEEDREAM_API_URL":"http://example.com"},clear=True),patch.object(server.urllib.request,"build_opener") as factory:
            with self.assertRaises(ValueError): server.generate(b"image")
            factory.assert_not_called()
    def test_gateway_auth_and_contract(self):
        gateway=server.Server(("127.0.0.1",0),server.Handler)
        thread=threading.Thread(target=gateway.serve_forever,daemon=True); thread.start()
        endpoint=f"http://127.0.0.1:{gateway.server_port}/v1/sketch"
        try:
            with patch.dict(os.environ,{"SKETCH_APP_TOKEN":"test-only-token"}),patch.object(server,"process",return_value={"version":1,"person_lines":[]}) as process:
                request=urllib.request.Request(endpoint,data=b'{}')
                with self.assertRaises(urllib.error.HTTPError) as caught: urllib.request.urlopen(request)
                self.assertEqual(401,caught.exception.code); process.assert_not_called()
                request=urllib.request.Request(endpoint,data=b'{"version":1}',headers={"Authorization":"Bearer test-only-token"})
                with urllib.request.urlopen(request) as response: self.assertEqual(1,json.load(response)["version"])
                process.assert_called_once_with({"version":1})
        finally: gateway.shutdown(); gateway.server_close(); thread.join()

if __name__=="__main__": unittest.main()
