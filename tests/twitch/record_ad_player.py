"""Records a public live channel for bin/test-twitch-ad-player: its stream at two sizes, its picture-by-picture
stream and the ads Twitch put at the start of a new session, as segments with their times. Signed out, a few dozen
requests, nothing about the user. SECONDS is how much of the stream itself every track gets: ads don't count, and the
probe plays about 70. Usage: python3 -I record_ad_player.py OUT_DIR [SECONDS]"""
import json
import pathlib
import re
import sys
import threading
import time
import urllib.parse
import urllib.request
import uuid

CLIENT_ID = "kd1unb4b3q4t58fwlpcbzcbnm76a8fp"
AGENT = "Dalvik/2.1.0 (Linux; U; Android 16)"


def http(url, body=None):
    headers = {"User-Agent": AGENT}
    if body is not None:
        headers.update({"Client-ID": CLIENT_ID, "Content-Type": "application/json"})
        body = json.dumps(body).encode()
    with urllib.request.urlopen(urllib.request.Request(url, data=body, headers=headers), timeout=10) as answer:
        return answer.read()


def gql(query, variables=None):
    return json.loads(http("https://gql.twitch.tv/gql", {"query": query, "variables": variables or {}}))["data"]


def renditions(channel, player):
    """A new session's renditions: height to playlist URL."""
    token = gql("query($c: String!, $p: PlaybackAccessTokenParams!) { streamPlaybackAccessToken(channelName: $c, "
                "params: $p) { signature value } }",
                {"c": channel, "p": {"platform": "android", "playerType": player}})["streamPlaybackAccessToken"]
    master = http("https://usher.ttvnw.net/api/channel/hls/%s.m3u8?" % channel + urllib.parse.urlencode({
        "token": token["value"], "sig": token["signature"], "player_backend": "Core", "allow_source": "true",
        "fast_bread": "true", "play_session_id": uuid.uuid4().hex, "transcode_mode": "cbr_v1"})).decode()
    found = {}
    for info, url in re.findall(r"#EXT-X-STREAM-INF:([^\n]*)\n(\S+)", master):
        size = re.search(r"RESOLUTION=\d+x(\d+)", info)
        if size and "avc1" in info:
            found.setdefault(int(size.group(1)), (info, url))
    return found


def segments(playlist):
    """Every listed segment: its start time, length, title, initialization section and URL."""
    found, tags, init = [], [], None
    for line in playlist.splitlines():
        if line.startswith("#EXT-X-MAP"):
            init = re.search(r'URI="([^"]*)"', line).group(1)
        elif line.startswith("#"):
            tags.append(line)
        elif line:
            info = next(tag for tag in tags if tag.startswith("#EXTINF"))
            length, _, title = info[8:].partition(",")
            time_tag = next(tag for tag in tags if tag.startswith("#EXT-X-PROGRAM-DATE-TIME"))
            found.append({"time": time_tag.split(":", 1)[1], "length": float(length), "title": title, "init": init,
                          "url": line, "cues": [tag for tag in tags if tag.startswith("#EXT-X-DATERANGE")]})
            tags = []
    return found


def main():
    out = pathlib.Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    seconds = int(sys.argv[2]) if len(sys.argv) > 2 else 80
    channels = [edge["node"]["broadcaster"]["login"] for edge in gql(
        "query { streams(first: 25) { edges { node { broadcaster { login } } } } }")["streams"]["edges"]
        if edge["node"].get("broadcaster")]
    for channel in channels:
        try:
            sizes = renditions(channel, "mobile_player")
            small = renditions(channel, "picture-by-picture")
            low = min((size for size in sizes if size >= 160), default=None)
            high = next((size for size in sorted(sizes) if size >= 480), None)
            backup = max(small, default=None)
            if not low or not high or not backup or low >= high:
                continue
            urls = {"main": sizes[high][1], "low": sizes[low][1], "backup": small[backup][1]}
            first = segments(http(urls["main"]).decode())
            if not first or first[0]["title"] == "live" or first[0]["length"] < 1.5:
                continue  # No ads at the start: another channel shows what they look like.
            if any("#EXT-X-MAP" in http(url).decode() for url in urls.values()):
                continue  # Fragmented MP4, of which the probe's player shows no picture, with Lurk off too.
            cue = next((tag for tag in first[0]["cues"] if "twitch-stitched-ad" in tag), "")
            if float((re.search(r"DURATION=([\d.]+)", cue) or [0, 0])[1]) < 14:
                continue  # Too short for the breaks the probe plays.
            break
        except OSError as error:
            print(channel, error)
    else:
        raise SystemExit("None of the top channels started a new session with ads; run this again later")
    print("recording", channel, "for", seconds, "s: stream", high, "and", low, ", picture-by-picture", backup)
    seen = {name: {} for name in urls}
    end = time.time() + 3 * seconds

    def enough():
        """Whether every track has its seconds of the stream, from where the last of them starts."""
        live = [[segment for segment in list(track.values()) if segment["title"] == "live"] for track in seen.values()]
        if not all(live):
            return False
        start = max(min(segment["time"] for segment in track) for track in live)
        return all(sum(s["length"] for s in track if s["time"] >= start) >= seconds for track in live)

    def poll(name):
        while time.time() < end and not enough():
            try:
                for segment in segments(http(urls[name]).decode()):
                    seen[name].setdefault(segment["time"], segment)
            except OSError as error:
                print(name, error)
            time.sleep(1.5)

    threads = [threading.Thread(target=poll, args=(name,)) for name in urls]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    files, manifest = {}, {"channel": channel, "sizes": {"main": high, "low": low, "backup": backup}, "tracks": {}}

    def save(url):
        if url is not None and url not in files:
            files[url] = "%03d.bin" % len(files)
            (out / files[url]).write_bytes(http(url))
        return files.get(url)

    for name in urls:
        listed = [seen[name][key] for key in sorted(seen[name])]
        for kind in ("ads", "live"):
            track = []
            for segment in listed:
                if (segment["title"] == "live") != (kind == "live"):
                    continue
                try:
                    track.append({"time": segment["time"], "length": segment["length"], "title": segment["title"],
                                  "cues": segment["cues"], "init": save(segment["init"]), "file": save(segment["url"])})
                except OSError as error:
                    print(name, kind, error)
            manifest["tracks"][name + "-" + kind] = track
    (out / "manifest.json").write_text(json.dumps(manifest))
    print({name: len(track) for name, track in manifest["tracks"].items()}, len(files), "files")


main()
