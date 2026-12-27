"""Screenshot list and captions, shared by the README animation and gallery.html."""
from pathlib import Path

SHOTS_DIR = Path("fastlane/metadata/android/en-US/images/phoneScreenshots")

# Only names that need more than "title case the filename".
OVERRIDES = {
    "home-screen": "Home",
    "downloads-queue": "Downloads",
    "download-parts": "Multi-part Download",
    "video-quality-picker": "Video Quality",
    "torrent-files": "Torrents",
    "wifi-transfer": "Wi-Fi Transfer",
}


def shot_files(folder: Path = SHOTS_DIR) -> list[Path]:
    return sorted(p for p in folder.iterdir() if p.suffix.lower() in (".png", ".jpg", ".jpeg"))


def caption(path: Path) -> str:
    """`07-wifi-transfer.png` -> `Wi-Fi Transfer`."""
    name = path.stem.lstrip("0123456789").lstrip("-_")
    return OVERRIDES.get(name, name.replace("-", " ").replace("_", " ").title())
