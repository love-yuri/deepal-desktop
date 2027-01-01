"""核对桌面包里的 SR 资源、只读运行库和编译边界，兼容独立包与合并包。"""

import hashlib
import json
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PREFIX = "assets/resources/sr/"
TRAFFIC_MODELS = (
    "box_truck", "bus", "cone", "large_bus", "large_truck", "person", "rider",
    "sedan", "semi", "suv", "truck", "two_wheeler", "van",
)
DDS_SHA256 = "9aa79b08c2d72d0b540af39ee1fc6fbe32d6b113489016ac45d99f9a11139b93"


def verify(apk: Path) -> None:
    """仅检查车机 arm64 产物，模拟器不带 DDS。"""
    with zipfile.ZipFile(apk) as archive:
        manifest = (ROOT / "resources/sr/manifest.json").read_bytes()
        if archive.read(PREFIX + "manifest.json") != manifest:
            raise ValueError("模型清单与本地不同")
        files = json.loads(manifest)["files"]
        models = {"models/ego_0.glb"}
        models.update(f"models/{name}_{lod}.glb" for name in TRAFFIC_MODELS for lod in range(3))
        if sorted(item["path"] for item in files) != sorted(models):
            raise ValueError("清单缺少车型或细节档位，或包含重复、未知的模型")
        for item in files:
            path = PREFIX + item["path"]
            if hashlib.sha256(archive.read(path)).hexdigest() != item["sha256"]:
                raise ValueError(f"模型摘要不匹配 {path}")
        assets = [n for n in archive.namelist() if n.startswith((PREFIX, "assets/sr/"))]
        if sorted(assets) != sorted(PREFIX + path for path in models | {"manifest.json"}):
            raise ValueError("场景资源缺失、重复或包含了非模型条目")
        if hashlib.sha256(archive.read("lib/arm64-v8a/libddsc.so")).hexdigest() != DDS_SHA256:
            raise ValueError("车端库版本错误")
        native = archive.read("lib/arm64-v8a/libdeepal_desktop.so")
        for name in (b"dds_create_reader", b"dds_takecdr", b"BasicObjfusion32", b"BasicMapRoadScene"):
            if name not in native:
                raise ValueError(f"缺少读取端 {name!r}")
        for name in (b"dds_create_writer", b"dds_write\0", b"DEEPAL_SR_UNAVAILABLE", b"ReplaySource",
                     b"queue_scene", "感知调试".encode()):
            if name in native:
                raise ValueError(f"不应包含 {name!r}")
    print(f"{apk.name}  SR OK  SHA-256 {hashlib.sha256(apk.read_bytes()).hexdigest()}")


if __name__ == "__main__":
    for name in sys.argv[1:] or [ROOT / "output/android/deepal-desktop.apk"]:
        verify(Path(name))
