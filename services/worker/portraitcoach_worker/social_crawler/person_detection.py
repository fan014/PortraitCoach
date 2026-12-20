"""Optional image-level person gate for review thumbnails.

Text cues alone confuse a scenic photo titled "水乡拍照" with a portrait.  When
enabled, this module runs a small COCO detector on the already-downloaded
review thumbnail and reports whether a person is actually visible.  It is an
optional runtime dependency, not part of the offline/unit-test path.
"""
from __future__ import annotations

import threading
from pathlib import Path
from typing import Any

MODEL_NAME = "ssdlite320_mobilenet_v3_large_coco"
DEFAULT_THRESHOLD = 0.25
SIGNIFICANT_THRESHOLD = 0.50
SIGNIFICANT_AREA = 0.03


class PersonDetectorUnavailable(RuntimeError):
    """torch/torchvision or the pretrained weights are not available."""


_MODEL: Any | None = None
_MODEL_LOCK = threading.Lock()


def _load_model() -> Any:
    global _MODEL
    if _MODEL is not None:
        return _MODEL
    with _MODEL_LOCK:
        if _MODEL is not None:
            return _MODEL
        try:
            from torchvision.models.detection import (
                SSDLite320_MobileNet_V3_Large_Weights,
                ssdlite320_mobilenet_v3_large,
            )
            weights = SSDLite320_MobileNet_V3_Large_Weights.DEFAULT
            model = ssdlite320_mobilenet_v3_large(weights=weights).eval()
        except Exception as exc:  # pragma: no cover - depends on host packages/network
            raise PersonDetectorUnavailable(str(exc)) from exc
        _MODEL = model
        return model


class PersonDetector:
    model_name = MODEL_NAME

    def __init__(self, threshold: float = DEFAULT_THRESHOLD) -> None:
        self.threshold = max(0.05, min(0.95, threshold))

    def detect(self, image_path: str | Path) -> dict[str, Any]:
        try:
            import torch
            from PIL import Image, ImageOps
            from torchvision.transforms.functional import pil_to_tensor
        except Exception as exc:  # pragma: no cover - optional dependency
            raise PersonDetectorUnavailable(str(exc)) from exc

        model = _load_model()
        with Image.open(image_path) as opened:
            image = ImageOps.exif_transpose(opened).convert("RGB")
        width, height = image.size
        tensor = pil_to_tensor(image).float() / 255.0
        with torch.no_grad():
            output = model([tensor])[0]

        people: list[dict[str, Any]] = []
        area_total = float(max(1, width * height))
        for box, label, score in zip(output["boxes"], output["labels"], output["scores"]):
            if int(label) != 1 or float(score) < self.threshold:
                continue
            x1, y1, x2, y2 = [float(value) for value in box]
            area_ratio = max(0.0, min(1.0, (x2 - x1) * (y2 - y1) / area_total))
            people.append({
                "confidence": round(float(score), 4),
                "area_ratio": round(area_ratio, 4),
                "bbox": [round(max(0.0, x1), 1), round(max(0.0, y1), 1),
                         round(min(float(width), x2), 1), round(min(float(height), y2), 1)],
            })
        people.sort(key=lambda item: (item["area_ratio"] * item["confidence"]), reverse=True)
        significant = [
            person for person in people
            if person["confidence"] >= SIGNIFICANT_THRESHOLD and person["area_ratio"] >= SIGNIFICANT_AREA
        ]
        return {
            "model": self.model_name,
            "threshold": self.threshold,
            "image_width": width,
            "image_height": height,
            "person_count": len(people),
            "significant_person_count": len(significant),
            "multi_person": len(significant) >= 2,
            "max_confidence": people[0]["confidence"] if people else None,
            "largest_area_ratio": people[0]["area_ratio"] if people else None,
            "main_bbox": people[0]["bbox"] if people else None,
            "people": people[:8],
        }


def create_person_detector() -> PersonDetector:
    # Loading the model here validates the optional dependency before crawling;
    # the detector object itself performs inference lazily on each preview.
    _load_model()
    return PersonDetector()
