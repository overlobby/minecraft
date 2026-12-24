"""Downloads and starts the real game, as a launcher would."""

import hashlib
import json
import os
import pathlib
import subprocess
import urllib.request
import zipfile
from concurrent.futures import ThreadPoolExecutor

CACHE = pathlib.Path(os.environ.get("OVERLOBBY_SMOKE_CACHE", pathlib.Path.home() / ".cache/overlobby-smoke"))
JDKS = pathlib.Path(os.environ.get("OVERLOBBY_JDKS", pathlib.Path.home() / ".jdks"))
MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
PAPER = "https://fill.papermc.io/v3/projects/paper"
FABRIC = "https://meta.fabricmc.net/v2/versions/loader"


def fetch(url, to, sha1=None):
    to = pathlib.Path(to)
    if to.exists() and (sha1 is None or hashlib.sha1(to.read_bytes()).hexdigest() == sha1):
        return to
    to.parent.mkdir(parents=True, exist_ok=True)
    part = to.with_name(to.name + ".part")
    request = urllib.request.Request(url, headers={"User-Agent": "smoke-test"})
    with urllib.request.urlopen(request, timeout=120) as answer:
        part.write_bytes(answer.read())
    part.rename(to)
    return to


def get_json(url, to):
    return json.loads(fetch(url, CACHE / to).read_text())


def vanilla(mc):
    path = CACHE / "versions" / mc / f"{mc}.json"
    if not path.exists():
        listed = json.loads(urllib.request.urlopen(MANIFEST, timeout=60).read())["versions"]
        fetch(next(v["url"] for v in listed if v["id"] == mc), path)
    return json.loads(path.read_text())


def java(major):
    return JDKS / f"temurin-{major}"


def maven_path(name):
    parts = name.split("@")
    ext = parts[1] if len(parts) > 1 else "jar"
    bits = parts[0].split(":")
    tail = "-" + bits[3] if len(bits) > 3 else ""
    return f"{bits[0].replace('.', '/')}/{bits[1]}/{bits[2]}/{bits[1]}-{bits[2]}{tail}.{ext}"


def allowed(thing):
    ok = "rules" not in thing
    for rule in thing.get("rules", []):
        os_rule = rule.get("os", {})
        fits = "features" not in rule and os_rule.get("name", "linux") == "linux" and "arch" not in os_rule
        if fits:
            ok = rule["action"] == "allow"
    return ok


def libraries(version):
    """Paths of the class path, and the jars with system libraries to unpack."""
    paths, natives, wanted = {}, [], []
    for lib in version["libraries"]:
        if not allowed(lib):
            continue
        bits = lib["name"].split("@")[0].split(":")
        key = (bits[0], bits[1], bits[3] if len(bits) > 3 else "")
        downloads = lib.get("downloads", {})
        artifact = downloads.get("artifact")
        path = artifact["path"] if artifact else maven_path(lib["name"])
        if artifact is None and downloads.get("classifiers") is None:
            url = lib.get("url", "https://libraries.minecraft.net/") + path
            wanted.append((url, path))
            paths[key] = path
        elif artifact:
            if artifact["url"]:
                wanted.append((artifact["url"], path))
            paths[key] = path
        if "linux" in lib.get("natives", {}):
            native = downloads["classifiers"][lib["natives"]["linux"]]
            wanted.append((native["url"], native["path"]))
            natives.append(native["path"])
    root = CACHE / "libraries"
    with ThreadPoolExecutor(16) as pool:
        list(pool.map(lambda w: fetch(w[0], root / w[1]), wanted))
    return [root / p for p in paths.values()], [root / p for p in natives]


def assets(version):
    index = version["assetIndex"]
    listed = get_json(index["url"], f"assets/indexes/{index['id']}.json")
    hashes = {o["hash"] for o in listed["objects"].values()}
    with ThreadPoolExecutor(32) as pool:
        list(pool.map(
            lambda h: fetch(f"https://resources.download.minecraft.net/{h[:2]}/{h}", CACHE / f"assets/objects/{h[:2]}/{h}"),
            hashes))


def installed(mc, loader, loader_version):
    """A NeoForge or Forge installation, made once by its own installer."""
    home = CACHE / f"{loader}-{loader_version}"
    done = home / "done"
    if not done.exists():
        home.mkdir(parents=True, exist_ok=True)
        (home / "launcher_profiles.json").write_text('{"profiles":{}}')
        base = ("https://maven.neoforged.net/releases/net/neoforged/neoforge" if loader == "neoforge"
                else "https://maven.minecraftforge.net/net/minecraftforge/forge")
        installer = fetch(f"{base}/{loader_version}/{loader}-{loader_version}-installer.jar", home / "installer.jar")
        tool = java(vanilla(mc)["javaVersion"]["majorVersion"]) / "bin/java"
        option = "--install-client" if loader == "neoforge" else "--installClient"
        subprocess.run([tool, "-jar", installer, option, home], cwd=home, check=True, stdout=subprocess.DEVNULL)
        option = "--install-server" if loader == "neoforge" else "--installServer"
        server = home / "server"
        server.mkdir(exist_ok=True)
        subprocess.run([tool, "-jar", installer, option, server], cwd=home, check=True, stdout=subprocess.DEVNULL)
        done.touch()
    return home


def client_version(mc, loader, loader_version):
    base = vanilla(mc)
    if loader == "vanilla":
        return base, None
    home = None
    if loader == "fabric":
        extra = get_json(f"{FABRIC}/{mc}/{loader_version}/profile/json", f"fabric/{mc}-{loader_version}.json")
    else:
        home = installed(mc, loader, loader_version)
        extra = next(json.loads(p.read_text()) for p in (home / "versions").glob("*/*.json") if p.stem != mc)
        for path in (home / "libraries").rglob("*.jar"):
            to = CACHE / "libraries" / path.relative_to(home / "libraries")
            if not to.exists():
                to.parent.mkdir(parents=True, exist_ok=True)
                os.link(path, to)
    merged = dict(base)
    merged["libraries"] = base["libraries"] + extra["libraries"]
    merged["mainClass"] = extra["mainClass"]
    merged["arguments"] = {
        kind: base["arguments"].get(kind, []) + extra.get("arguments", {}).get(kind, []) for kind in ("game", "jvm")}
    merged["id"] = extra["id"]
    return merged, home


def flatten(arguments):
    for one in arguments:
        if isinstance(one, str):
            yield one
        elif allowed(one):
            value = one["value"]
            yield from [value] if isinstance(value, str) else value


def client_command(mc, loader, loader_version, folder, name, uuid, properties, extra):
    """The command line of one player's game."""
    version, home = client_version(mc, loader, loader_version)
    base = vanilla(mc)
    assets(base)
    class_path, natives = libraries(version)
    jar = fetch(base["downloads"]["client"]["url"], CACHE / f"versions/{mc}/{mc}.jar")
    if home:
        # These loaders look for the game's jar under this name, to leave it out.
        renamed = folder / f"{version['id']}.jar"
        if not renamed.exists():
            renamed.symlink_to(jar)
        jar = renamed
    unpacked = folder / "natives"
    unpacked.mkdir(parents=True, exist_ok=True)
    for native in natives:
        with zipfile.ZipFile(native) as archive:
            archive.extractall(unpacked, [n for n in archive.namelist() if n.endswith(".so")])
    values = {
        "auth_player_name": name, "version_name": version["id"], "game_directory": folder,
        "assets_root": CACHE / "assets", "assets_index_name": base["assetIndex"]["id"], "auth_uuid": uuid,
        "auth_access_token": "token-" + name, "clientid": "0", "auth_xuid": "0", "user_type": "msa",
        "version_type": "release", "natives_directory": unpacked, "launcher_name": "smoke",
        "launcher_version": "1", "library_directory": CACHE / "libraries", "classpath_separator": ":",
        "classpath": ":".join(str(p) for p in class_path + [jar]),
    }

    def fill(text):
        for key, value in values.items():
            text = text.replace("${" + key + "}", str(value))
        return text

    major = version["javaVersion"]["majorVersion"]
    return ([str(java(major) / "bin/java"), "-Xmx1400m", f"-Duser.home={folder}"]
            + [f"-D{k}={v}" for k, v in properties.items()]
            + [fill(a) for a in flatten(version["arguments"]["jvm"])]
            + [version["mainClass"]]
            + [fill(a) for a in flatten(version["arguments"]["game"])]
            + ["--width", "960", "--height", "600"] + extra)


def paper(mc):
    """The newest build of this version."""
    ask = urllib.request.Request(f"{PAPER}/versions/{mc}/builds/latest", headers={"User-Agent": "smoke-test/1"})
    with urllib.request.urlopen(ask, timeout=60) as answer:
        build = json.load(answer)["downloads"]["server:default"]
    return fetch(build["url"], CACHE / "paper" / build["name"])


def server_command(mc, loader, loader_version, folder, properties):
    version = vanilla(mc)
    tool = str(java(version["javaVersion"]["majorVersion"]) / "bin/java")
    flags = ["-Xmx1400m", f"-Duser.home={folder}"] + [f"-D{k}={v}" for k, v in properties.items()]
    if loader == "paper":
        return [tool] + flags + ["-jar", str(paper(mc)), "nogui"]
    if loader == "fabric":
        installers = json.loads(urllib.request.urlopen("https://meta.fabricmc.net/v2/versions/installer", timeout=60).read())
        launcher = fetch(f"{FABRIC}/{mc}/{loader_version}/{installers[0]['version']}/server/jar",
                         CACHE / f"fabric/server-{mc}-{loader_version}.jar")
        return [tool] + flags + ["-jar", str(launcher), "nogui"]
    home = installed(mc, loader, loader_version) / "server"
    args = next((home / "libraries").rglob("unix_args.txt"))
    # The paths in that file start from the server's own folder.
    for name in ("libraries",):
        link = folder / name
        if not link.exists():
            link.symlink_to(home / name)
    return [tool] + flags + [f"@{args}", "nogui"]


class Box:
    """The processes and screens of one test."""

    def __init__(self, work):
        self.work = work
        self.all = []

    def start(self, command, folder, log, display=None, stdin=None):
        env = dict(os.environ, HOME=str(self.work))
        if display:
            env["DISPLAY"] = f":{display}"
        process = subprocess.Popen(
            [str(part) for part in command], cwd=folder, env=env, stdin=stdin or subprocess.DEVNULL,
            stdout=open(log, "w"), stderr=subprocess.STDOUT, text=True)
        self.all.append(process)
        return process

    def screen(self, display):
        self.all.append(subprocess.Popen(
            ["Xvfb", f":{display}", "-screen", "0", "960x600x24"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL))

    def on(self, display, *command):
        return subprocess.run(command, env=dict(os.environ, DISPLAY=f":{display}"), capture_output=True, text=True)

    def shot(self, display, to):
        to.parent.mkdir(parents=True, exist_ok=True)
        self.on(display, "import", "-window", "root", str(to))

    def end(self):
        for process in self.all:
            process.kill()
