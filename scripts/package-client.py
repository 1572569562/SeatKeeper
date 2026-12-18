#!/usr/bin/env python3
"""Build the student app and a native installer on macOS or Windows."""
import argparse
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile

CLIENT = Path(__file__).resolve().parents[1] / "seatkeeper-client"
NAME = "SeatKeeper"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dest", type=Path, default=CLIENT / "target" / "dist",
                        help="empty output directory")
    parser.add_argument("--version", default="1.0.0", help="installer version (major >= 1 on macOS)")
    parser.add_argument("--image-only", action="store_true", help="skip native installer")
    parser.add_argument("--settings", type=Path, help="Maven settings.xml")
    args = parser.parse_args()

    mvn = shutil.which("mvn")
    java_home = Path(os.environ.get("JAVA_HOME", ""))
    system = platform.system()
    jpackage = java_home / "bin" / ("jpackage.exe" if system == "Windows" else "jpackage")
    if not mvn or not jpackage.is_file():
        parser.error("set JAVA_HOME to JDK 17 and add Maven to PATH")

    # JavaFX native libraries must match the JDK, even when Python runs under Rosetta.
    release = (java_home / "release").read_text(encoding="utf-8")
    arch = next(line.split('"')[1] for line in release.splitlines() if line.startswith("OS_ARCH="))
    classifier = {("Darwin", "aarch64"): "mac-aarch64", ("Darwin", "x86_64"): "mac",
                  ("Darwin", "amd64"): "mac",
                  ("Windows", "amd64"): "win", ("Windows", "x86_64"): "win"}.get((system, arch))
    if not classifier:
        parser.error(f"unsupported platform {system} / {arch}")
    dest = args.dest.resolve()
    dest.mkdir(parents=True, exist_ok=True)
    if any(dest.iterdir()):
        parser.error(f"{dest} is not empty. Pick another --dest directory.")

    # Build the standalone module in a fresh directory to exclude prior platform
    # binaries, test fixtures and any unrelated files under target/.
    with tempfile.TemporaryDirectory(prefix="seatkeeper-") as temp:
        build = Path(temp)
        shutil.copyfile(CLIENT / "pom.xml", build / "pom.xml")
        shutil.copytree(CLIENT / "src", build / "src")
        settings = ["--settings", str(args.settings.resolve())] if args.settings else []
        subprocess.run([mvn, "-B", "-ntp", *settings, f"-Djavafx.platform={classifier}", "package",
                        "org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies",
                        "-DincludeScope=runtime"], cwd=build, check=True)
        target = build / "target"
        [jar] = target.glob("seatkeeper-client-*.jar")
        libs = target / "dependency"
        shutil.copyfile(jar, libs / jar.name)
        # Load JavaFX as named modules even though our main jar is on the classpath.
        fx = libs / "javafx"
        fx.mkdir()
        for module in libs.glob("javafx-*.jar"):
            module.rename(fx / module.name)
        package = [str(jpackage), "--name", NAME, "--app-version", args.version, "--dest", str(dest)]
        subprocess.run([*package, "--type", "app-image", "--input", str(libs), "--main-jar", jar.name,
                        "--main-class", "com.seatkeeper.client.Launcher",
                        "--java-options", "--module-path=$APPDIR/javafx",
                        "--java-options", "--add-modules=javafx.controls",
                        "--add-modules", "java.desktop,java.net.http,java.sql,jdk.unsupported,"
                        "jdk.crypto.ec,jdk.localedata,jdk.charsets"], check=True)

        if not args.image_only and system == "Darwin":
            # jpackage's DMG step tries to automate Finder. Create the drag-to-
            # install disk image directly so unattended builds need no GUI.
            stage = build / "dmg"
            stage.mkdir()
            app = NAME + ".app"
            shutil.copytree(dest / app, stage / app, symlinks=True)
            (stage / "Applications").symlink_to("/Applications")
            image = dest / f"{NAME}-{args.version}.dmg"
            subprocess.run(["hdiutil", "create", "-volname", NAME, "-format", "UDZO",
                            "-srcfolder", str(stage), str(image)], check=True)
            subprocess.run(["hdiutil", "verify", str(image)], check=True)
        elif not args.image_only:
            subprocess.run([*package, "--type", "msi", "--app-image", str(dest / NAME),
                            "--win-menu", "--win-shortcut"], check=True)
    print(f"SeatKeeper ({classifier}): {dest}")


if __name__ == "__main__":
    main()
