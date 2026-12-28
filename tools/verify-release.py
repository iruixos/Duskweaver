#!/usr/bin/env python3
"""Verify a local Duskweaver build. This command never creates a tag or pushes files."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
from xml.etree import ElementTree
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "com/iruixos/duskweaver/"
MAVEN = "META-INF/maven/com.iruixos/Duskweaver/"


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT, text=True).strip()


def checkout(tag):
    commit = git("rev-parse", "HEAD")
    require(git("branch", "--show-current") == "main", "Check this release on main")
    require(not git("status", "--porcelain", "--untracked-files=all"), "Commit the reviewed source before checking the release")
    if git("tag", "--list", tag):
        require(git("rev-parse", f"refs/tags/{tag}^{{commit}}") == commit, f"{tag} refers to another commit")
    return commit


def check_jar(root, jar, version, paper, java):
    require(jar.is_file(), f"Missing {jar.name}. Run mvn clean verify first")
    resources = root / "src/main/resources"
    sources = root / "src/main/java"
    classes = {file.relative_to(sources).with_suffix(".class").as_posix() for file in sources.rglob("*.java")}
    require(PACKAGE + "DuskweaverPlugin.class" in classes, "Missing plugin entry point")
    files = {"META-INF/LICENSE": (root / "LICENSE").read_bytes(), MAVEN + "pom.xml": (root / "pom.xml").read_bytes()}
    for resource in resources.rglob("*"):
        if resource.is_file():
            name = resource.relative_to(resources).as_posix()
            data = resource.read_bytes()
            if name == "plugin.yml":
                data = data.replace(b"${project.version}", version.encode())
            files[name] = data
    with ZipFile(jar) as archive:
        names = set(archive.namelist())
        require(len(names) == len(archive.infolist()) and archive.testzip() is None, "Duplicate or corrupt JAR entries")
        for name, expected in files.items():
            require(name in names and archive.read(name) == expected, f"Missing or stale {name}")
        descriptor = archive.read("plugin.yml").decode().splitlines()
        for line in ["name: Duskweaver", "main: com.iruixos.duskweaver.DuskweaverPlugin",
                     f"version: '{version}'", f"api-version: '{paper.split('.build.')[0]}'"]:
            require(line in descriptor, f"Expected packaged descriptor line {line}")
        properties = archive.read(MAVEN + "pom.properties").decode().splitlines()
        require({f"version={version}", "artifactId=Duskweaver", "groupId=com.iruixos"} <= set(properties),
                "Maven artifact metadata mismatch")
        require(classes <= names, f"Missing classes: {sorted(classes - names)}")
        for name in names:
            if name.endswith("/") or name in files or name in {"META-INF/MANIFEST.MF", MAVEN + "pom.properties"}:
                continue
            owner = name.partition("$")[0].removesuffix(".class") + ".class"
            require(name.endswith(".class") and owner in classes, f"Unexpected JAR file {name}")
            header = archive.read(name)[:8]
            require(header[:4] == bytes.fromhex("cafebabe") and int.from_bytes(header[6:], "big") == java + 44,
                    f"Wrong Java target in {name}")


def digest(file):
    print(f"{hashlib.sha256(file.read_bytes()).hexdigest()}  {file.name}")


def build(commit, tag, jar, version, paper, java):
    jar.parent.mkdir(exist_ok=True)
    with TemporaryDirectory(dir=jar.parent) as temp:
        archive = Path(temp) / f"{jar.stem}-source.zip"
        prefix = f"Duskweaver-{version}"
        subprocess.run(["git", "archive", "--format=zip", f"--prefix={prefix}/", f"--output={archive}", commit],
                       cwd=ROOT, check=True, env={**os.environ, "TZ": "UTC"})
        source = Path(temp) / prefix
        # Maven retains resource permissions in the JAR. Normalize only this disposable export.
        old = os.umask(0o022)
        try:
            with ZipFile(archive) as inputs:
                require(inputs.comment.decode() == commit, "Source archive commit mismatch")
                inputs.extractall(temp)
            subprocess.run(["mvn", "-B", "-ntp", "clean", "verify"], cwd=source, check=True)
        finally:
            os.umask(old)
        candidate = source / "target" / jar.name
        check_jar(source, candidate, version, paper, java)
        require(checkout(tag) == commit, "HEAD changed during the build")
        output = archive.replace(jar.parent / archive.name)
        candidate.replace(jar)
        digest(output)


def verify(args):
    pom = ElementTree.parse(ROOT / "pom.xml")
    version = pom.findtext("{*}version", "")
    paper = pom.findtext("{*}properties/{*}paper.version", "")
    java = int(pom.findtext("{*}properties/{*}maven.compiler.release", "0"))
    require(re.fullmatch(r"\d+\.\d+\.\d+", version), f"Unexpected main version {version}")
    require(re.fullmatch(r"\d+\.\d+(?:\.\d+)?\.build\.\d+-(?:alpha|beta|stable)", paper) and java >= 25,
            "Missing Paper or Java build target")
    require(pom.findtext("{*}artifactId") == "Duskweaver", "Unexpected plugin artifact")
    require(pom.findtext("{*}groupId") == "com.iruixos", "Unexpected plugin group")
    tag = f"release-{version}"
    require(args.tag is None or args.tag == tag, f"Expected tag {tag}, received {args.tag}")
    jar = ROOT / "target" / f"Duskweaver-{version}.jar"
    notes = ROOT / f"RELEASE-NOTES-{version}.md"
    readme = (ROOT / "README.md").read_text(encoding="utf-8")
    require(notes.is_file() and notes.read_text(encoding="utf-8").splitlines()[0] == f"# Duskweaver {version}",
            "Check release note version")
    for expected in [f"Duskweaver {version}", jar.name, notes.name, tag, paper, f"Java {java}"]:
        require(expected in readme, f"Check README for {expected}")
    for image in ("assets/icon2.png", "assets/header2.png"):
        require(f'src="{image}"' in readme and (ROOT / image).is_file(), f"Check README image {image}")
    require("github/assets-dl/iruixos/Duskweaver/total" in readme
            and "https://iruixos.com/#plugins/duskweaver" in readme, "Check README links")
    commit = checkout(tag) if (ROOT / ".git").exists() else None
    if commit:
        print(f"Source {commit}", flush=True)
    if args.build:
        require(commit and args.tag, "Use --build with --tag in a clean main checkout")
        build(commit, tag, jar, version, paper, java)
    else:
        check_jar(ROOT, jar, version, paper, java)
    print(f"{tag} · Paper {paper} · Java {java}")
    digest(jar)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tag", help="proposed release tag, e.g. release-1.5.1")
    parser.add_argument("--build", action="store_true", help="build from the exact Git source ZIP in target/")
    verify(parser.parse_args())
