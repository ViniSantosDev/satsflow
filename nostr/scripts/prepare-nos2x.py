"""Download the tested nos2x package from the Chrome Web Store."""
import hashlib
import io
import json
from pathlib import Path
import urllib.request
import zipfile

URL = (
    "https://clients2.google.com/service/update2/crx?response=redirect"
    "&prodversion=145.0.0.0&acceptformat=crx2,crx3"
    "&x=id%3Dkpgefcfmnafjgpblomihpgmejjdanjjp%26uc"
)
SHA256 = "a96fa0b233ccc067c8ad0f90a08c0a903b79a09f3f95b5bb442e818c7caa3c05"
target = Path(__file__).resolve().parents[1] / ".cache" / "nos2x"
with urllib.request.urlopen(URL, timeout=60) as response:
    data = response.read()
if hashlib.sha256(data).hexdigest() != SHA256:
    raise SystemExit("nos2x package changed. Review the release before updating the checksum.")
with zipfile.ZipFile(io.BytesIO(data)) as package:
    manifest = json.loads(package.read("manifest.json"))
    if manifest["name"] != "nos2x" or manifest["version"] != "2.5.2":
        raise SystemExit("Unexpected nos2x manifest.")
    for name in package.namelist():
        if not (target / name).resolve().is_relative_to(target.resolve()):
            raise SystemExit("Invalid archive path.")
    package.extractall(target)
print("nos2x 2.5.2 verified and extracted.")
