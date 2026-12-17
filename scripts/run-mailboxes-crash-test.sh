#!/usr/bin/env bash
# Real-server proof of the mailboxes crash safety: kill -9 the server at several moments of a burst of mail actions,
# start it again on the same files, and compare what is on disk and what the mod offers with what the server said it did.
# Mail is text only (no items, no coins), so the thing to prove is: every message the server told its sender "Sent" for is
# on disk exactly once, reads and deletes the server answered are still true, no id is reused, nothing else changed.
#
#   JAVA_HOME=<jdk 25> MC_SERVER_JAR=<official server.jar> ARBOR_REPO=<arbor checkout, built: ./gradlew jars> \
#     ARBOR_SERVER_DIR=<empty folder with the accepted eula.txt> /root/scratch/heavy-run.sh scripts/run-mailboxes-crash-test.sh
#
# Needs build/libs/mailboxes.jar (./gradlew jar) and the arbor agent jar. One fresh world per scenario
# (MAILBOXES_CRASH_SCENARIOS="A B C" by default):
#   A. kill -9 straight after the last success message (no save-all)
#   B. `save-all flush` first, then kill -9
#   C. kill -9 in the middle of a burst of 8 sends (after the 3rd success line)
# Each scenario: AliceBot and BobBot (--events mode, driven from the console with `execute as`) send, read and delete
# mail; the server is killed; the files under arbor-data/mailboxes are checked BEFORE the restart; after the restart
# BobBot lists his mail and AliceBot sends once more, which must get an id above every old one.
# Loopback only (127.0.0.1), offline mode; only our own server PID is killed.
set -euo pipefail
HERE="$(cd "$(dirname "$0")/.." && pwd)"
: "${JAVA_HOME:?set JAVA_HOME to a JDK 25}"
: "${MC_SERVER_JAR:?set MC_SERVER_JAR to the official server jar}"
: "${ARBOR_SERVER_DIR:?set ARBOR_SERVER_DIR to the test server folder}"
if [ -z "${ARBOR_REPO:-}" ]; then ARBOR_REPO="$HERE/../arbor"; [ -d "$ARBOR_REPO" ] || ARBOR_REPO="$HERE/../mc-arbor"; fi
ARBOR_REPO="$(cd "$ARBOR_REPO" && pwd)"
DIR="${ARBOR_SERVER_DIR:?}"
PORT="${ARBOR_PORT:-25705}"
SCENARIOS="${MAILBOXES_CRASH_SCENARIOS:-A B C}"
export DO_NOT_TRACK=1
source "$ARBOR_REPO/scripts/test-server-lib.sh"

arbor_port_free "$PORT" || { echo "port $PORT is in use; set ARBOR_PORT" >&2; exit 1; }
[ -f "$HERE/build/libs/mailboxes.jar" ] || { echo "build/libs/mailboxes.jar missing: run ./gradlew jar first" >&2; exit 1; }
[ -f "$ARBOR_REPO/build/jars/arbor-agent.jar" ] || { echo "arbor agent jar missing: run ./gradlew jars in $ARBOR_REPO" >&2; exit 1; }
export ARBOR_AGENT="$ARBOR_REPO/build/jars/arbor-agent.jar"
BOT="$ARBOR_REPO/scripts/join_bot.py"
as() { echo "execute as $1 run ${*:2}" >&3; }
mkdir -p "$DIR"
cd "$DIR"
trap arbor_cleanup EXIT

# wait until the log holds at least N lines matching a pattern (wait_for stops at the first one)
wait_count() { # pattern n seconds
  for _ in $(seq 1 $(( $3 * ${ARBOR_WAIT_SCALE:-3} ))); do
    [ "$(grep -c -- "$1" "$LOG" || true)" -ge "$2" ] && return 0
    kill -0 "$PID" 2>/dev/null || { echo "server exited early" >&2; tail -30 "$LOG" >&2; exit 1; }
    sleep 1
  done
  echo "timed out waiting for $2 x: $1" >&2; tail -30 "$LOG" >&2; exit 1
}
kill_hard() { # kill -9 our own server PID: no save, no shutdown hook
  kill -9 "$PID"; wait "$PID" 2>/dev/null || true; exec 3>&-; rm -f console.in; PID=""
}
# the mailboxes on disk, one line per player file: "<file id> 1:r:text 3:n:text ... next=6"; r = read, n = unread
mbx_state() {
  python3 -I - "$DIR/arbor-data/mailboxes/players" <<'PY'
import os, sys
d = sys.argv[1]
if not os.path.isdir(d):
    sys.exit(0)
for f in sorted(os.listdir(d)):
    if not f.endswith(".properties"):
        continue
    ids, nxt, bad = [], None, 0
    for line in open(os.path.join(d, f), encoding="utf-8"):
        line = line.rstrip("\n")
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        if k == "next":
            nxt = v
        elif k.startswith("mail."):
            parts = v.split("|", 4)
            if len(parts) != 5:
                bad += 1
            else:
                ids.append("%s:%s:%s" % (k[5:], "n" if parts[1] == "1" else "r", parts[4]))
    ids.sort(key=lambda x: int(x.split(":")[0]))
    print(f[:-11] + " " + " ".join(ids) + " next=" + str(nxt) + (" BAD=%d" % bad if bad else ""))
PY
}
join_bots() { # log suffix
  python3 -I "$BOT" "$PORT" AliceBot 400 --events > "alice$1.log" 2>&1 &
  ALICE_PID=$!
  python3 -I "$BOT" "$PORT" BobBot 400 --events > "bob$1.log" 2>&1 &
  BOB_PID=$!
  wait_for 'AliceBot joined the game' 40
  wait_for 'BobBot joined the game' 40
  sleep 3
}
bots_leave() { # after a kill the sockets are dead already and there is no console any more
  if [ -n "$PID" ]; then
    echo "tellraw AliceBot \"arbor-cue leave\"" >&3; echo "tellraw BobBot \"arbor-cue leave\"" >&3
  fi
  wait "$ALICE_PID" "$BOB_PID" 2>/dev/null || true
}
fresh_server() {
  rm -rf "${DIR:?}/world" "${DIR:?}/arbor-data"
  rm -f "${DIR:?}"/*.log
  mkdir -p "${DIR:?}/mods"
  arbor_prepare_dir "$DIR" "$PORT" 1
  rm -f "${DIR:?}"/mods/*.jar
  cp "$HERE/build/libs/mailboxes.jar" "$DIR/mods/"
  if [ -n "${ARBOR_TEST_REQUIRES:-}" ]; then
    python3 -I - "$DIR/mods/mailboxes.jar" "$ARBOR_TEST_REQUIRES" <<'PY'
import sys, zipfile, shutil, re
jar, ver = sys.argv[1], sys.argv[2]
tmp = jar + ".tmp"
with zipfile.ZipFile(jar) as zin, zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as zout:
    for i in zin.infolist():
        data = zin.read(i.filename)
        if i.filename == "arbor-mod.properties":
            data = re.sub(rb"(?m)^requires-arbor=.*$", b"requires-arbor=" + ver.encode(), data)
        zout.writestr(i, data)
shutil.move(tmp, jar)
PY
  fi
}

fail=0
for S in $SCENARIOS; do
  echo "== scenario $S"
  fresh_server
  start_server "console-$S-1.log"
  wait_for 'loaded: /mail (send, list, read, delete)' 60
  wait_for 'Done (' 240
  join_bots "-$S-1"
  # baseline: Alice sends 3 to Bob, Bob reads #1 and deletes #2, then one reply goes back to Alice
  for t in m1 m2 m3; do as AliceBot mail send BobBot "$t"; done
  wait_count 'AliceBot sent a message to BobBot' 3 40
  as BobBot mail read 1;   wait_for 'BobBot read message #1 from AliceBot' 20
  as BobBot mail delete 2; wait_for 'BobBot deleted message #2' 20
  as BobBot mail send AliceBot r1; wait_for 'BobBot sent a message to AliceBot' 20
  echo "save-all flush" >&3; wait_for 'Saved the game' 60
  echo "baseline on disk:"; mbx_state
  # the burst, with the success lines counted so that "told done" can be compared with the disk
  base_sent=$(grep -c 'sent a message to' "$LOG" || true)
  case "$S" in
    C)
      for t in b1 b2 b3 b4 b5 b6 b7 b8; do as AliceBot mail send BobBot "$t"; done
      wait_count 'sent a message to' $((base_sent + 3)) 40
      kill_hard
      ;;
    *)
      for t in m4 m5; do as AliceBot mail send BobBot "$t"; done
      wait_count 'sent a message to' $((base_sent + 2)) 40
      as BobBot mail read 3;   wait_for 'BobBot read message #3 from AliceBot' 20
      as BobBot mail delete 1; wait_for 'BobBot deleted message #1' 20
      as BobBot mail send AliceBot r2; wait_count 'BobBot sent a message to AliceBot' 2 20
      if [ "$S" = B ]; then echo "save-all flush" >&3; wait_count 'Saved the game' 2 60; fi
      kill_hard   # straight after the last success message (A) or after the second flush (B)
      ;;
  esac
  bots_leave
  told=$(grep -c 'sent a message to' "console-$S-1.log" || true)
  echo "the server said 'sent' $((told - base_sent)) time(s) in the burst"
  AFTER="$(mbx_state)"
  echo "on disk after the kill, before the restart:"; echo "$AFTER"
  find arbor-data -name '*.tmp' | sed 's/^/NOTE leftover temp file (harmless, replaced by the next save): /'
  if echo "$AFTER" | grep -q 'BAD='; then echo "FAIL[$S]: an entry on disk does not parse" >&2; fail=1; fi
  AFTER="$AFTER" python3 -I - "$S" "$told" "$base_sent" <<'PY' || fail=1
import os, re, sys
scen, told, base = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
rows = [l for l in os.environ["AFTER"].splitlines() if l.strip()]
def msgs(line):
    return [m for m in line.split() if re.match(r"^\d+:[rn]:", m)]
bobrow = next((l for l in rows if any(m.endswith(":m3") for m in msgs(l))), None)
alicerow = next((l for l in rows if any(m.endswith(":r1") for m in msgs(l))), None)
if not bobrow or not alicerow:
    print("FAIL[%s]: the baseline mailboxes are not on disk" % scen)
    sys.exit(1)
ok = True
ids = [int(m.split(":")[0]) for m in msgs(bobrow)]
texts = [m.split(":", 2)[2] for m in msgs(bobrow)]
nxt = int(re.search(r"next=(\d+)", bobrow).group(1))
if len(ids) != len(set(ids)):
    print("FAIL[%s]: an id is used twice" % scen); ok = False
if nxt <= max(ids):
    print("FAIL[%s]: next=%d is not above the highest id %d" % (scen, nxt, max(ids))); ok = False
if 2 in ids:
    print("FAIL[%s]: message #2 was deleted before the burst but is back" % scen); ok = False
if scen in ("A", "B"):
    # everything the burst told its players is on disk: m4 m5 sent, #3 read, #1 deleted, r2 sent to Alice
    if 1 in ids:
        print("FAIL[%s]: #1 was deleted (told) but is still there" % scen); ok = False
    for want in ("m3", "m4", "m5"):
        if want not in texts:
            print("FAIL[%s]: %s is missing" % (scen, want)); ok = False
    if not any(m.startswith("3:r:") for m in msgs(bobrow)):
        print("FAIL[%s]: #3 was read (told) but is unread" % scen); ok = False
    if len([m for m in msgs(alicerow) if m.endswith(":r2")]) != 1:
        print("FAIL[%s]: r2 should be in Alice's box exactly once" % scen); ok = False
else:
    burst = [t for t in texts if re.match(r"^b\d$", t)]
    sent = told - base
    if len(burst) < sent or len(burst) > sent + 1:
        print("FAIL[%s]: the server told %d sends done, the disk holds %d burst messages" % (scen, sent, len(burst))); ok = False
    if len(burst) != len(set(burst)):
        print("FAIL[%s]: a burst message is stored twice" % scen); ok = False
print(("ok   [%s] the disk matches what the server said" if ok else "FAIL[%s] see above") % scen)
sys.exit(0 if ok else 1)
PY
  # restart on the same files: the mod loads, offers the same mail, and the next message gets a new id
  start_server "console-$S-2.log"
  wait_for 'loaded: /mail (send, list, read, delete)' 60
  wait_for 'Done (' 240
  join_bots "-$S-2"
  as BobBot mail list; wait_for 'BobBot listed: [0-9]* message' 20
  as AliceBot mail send BobBot after-restart; wait_for 'AliceBot sent a message to BobBot' 20
  AFTER2="$(mbx_state)"
  echo "after the restart and one more message:"; echo "$AFTER2"
  BEFORE="$AFTER" AFTER2="$AFTER2" python3 -I - <<'PY' || fail=1
import os, re
def ids(s):
    row = next((l for l in s.splitlines() if re.search(r":(m3)( |$)", l)), "")
    return [int(m.split(":")[0]) for m in row.split() if re.match(r"^\d+:[rn]:", m)]
old, new = ids(os.environ["BEFORE"]), ids(os.environ["AFTER2"])
fresh = [i for i in new if i not in old]
if len(fresh) != 1 or fresh[0] <= max(old):
    print("FAIL: the message after the restart did not get a new highest id: old=%s new=%s" % (old, new)); raise SystemExit(1)
if [i for i in old if i not in new]:
    print("FAIL: a message vanished across the restart"); raise SystemExit(1)
print("ok   the restart kept every message and the next id (%d) is new" % fresh[0])
PY
  grep -E 'ERROR|Exception' "console-$S-2.log" | head -5 | sed 's/^/NOTE log: /' || true
  bots_leave
  stop_server
done
if [ "$fail" != 0 ]; then echo "mailboxes crash test: FAIL" >&2; exit 1; fi
trap - EXIT
echo "mailboxes crash test: PASS"
