"""Run against the compiled plugin and real Jimmer artifacts, without starting IDEA."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile
from urllib.request import urlopen

repo = Path(__file__).resolve().parent.parent
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("plugin_lib", type=Path, help="lib folder of the built plugin")
parser.add_argument("idea_lib", type=Path, help="IDE SDK lib folder")
parser.add_argument("--cache", type=Path, default=repo / "build/jimmer-matrix")
parser.add_argument("versions", nargs="*", help="defaults to the full checksum manifest")
args = parser.parse_args()
manifest = repo / "core/src/main/resources/jimmer-sha256.properties"
versions = [line.split(".core=")[0] for line in manifest.read_text().splitlines() if ".core=" in line]
dirs = []
for version in args.versions or versions:
    if version not in versions:
        parser.error(f"unverified version: {version}")
    directory = args.cache / version
    directory.mkdir(parents=True, exist_ok=True)
    for artifact in ("core", "sql", "apt", "dto-compiler", "ksp"):
        target = directory / (artifact + ".jar")
        if not target.exists():
            base = "https://repo.maven.apache.org/maven2/org/babyfish/jimmer"
            with urlopen(f"{base}/jimmer-{artifact}/{version}/jimmer-{artifact}-{version}.jar", timeout=60) as response:
                target.write_bytes(response.read())
    dirs.append(str(directory))

# The consumer classpath must not include any of the plugin's own Jimmer libraries.
dependencies = os.pathsep.join(str(p) for p in args.plugin_lib.glob("*.jar") if not p.name.startswith("jimmer-"))
classpath = os.pathsep.join(str(p / "*") for p in (args.plugin_lib, args.idea_lib))
with tempfile.TemporaryDirectory() as temp:
    subprocess.run(["javac", "-proc:none", "-cp", classpath, "-d", temp,
                    str(repo / "verification/AdapterLinkage.java"),
                    str(repo / "verification/CompilerMatrix.java")], check=True)
    subprocess.run(["java", "-XX:TieredStopAtLevel=1", "-Xmx512m", "-Djava.io.tmpdir=" + temp,
                    "-cp", temp + os.pathsep + classpath, "CompilerMatrix", dependencies, *dirs], check=True)
