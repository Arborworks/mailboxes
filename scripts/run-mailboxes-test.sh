#!/usr/bin/env bash
# Proves mailboxes on a real 26.3 server with the arbor agent and arbor's scripted client (join_bot.py).
#
#   JAVA_HOME=<jdk 25> MC_SERVER_JAR=<official server.jar> ARBOR_REPO=<arbor checkout> \
#     ARBOR_SERVER_DIR=<empty folder with the accepted eula.txt> scripts/run-mailboxes-test.sh
#
# Server run 1: BobBot joins (empty mailbox) and leaves. AliceBot sends BobBot a message while he is offline,
#   tries an unknown recipient and herself. The server is then KILLED (kill -9, its own PID): a crash.
# Server run 2 (same data): a probe mod uses the MailboxesApi service to send to BobBot. BobBot joins: told
#   about 2 unread, lists them, reads #1 (it survived the crash), the unread count drops, deletes #1.
# Loopback only (127.0.0.1), offline mode; the server is stopped by its own PID every time.
set -euo pipefail
HERE="$(cd "$(dirname "$0")/.." && pwd)"
: "${JAVA_HOME:?set JAVA_HOME to a JDK 25}"
: "${MC_SERVER_JAR:?set MC_SERVER_JAR to the official server jar}"
: "${ARBOR_SERVER_DIR:?set ARBOR_SERVER_DIR to the test server folder}"
if [ -z "${ARBOR_REPO:-}" ]; then ARBOR_REPO="$HERE/../arbor"; [ -d "$ARBOR_REPO" ] || ARBOR_REPO="$HERE/../mc-arbor"; fi
ARBOR_REPO="$(cd "$ARBOR_REPO" && pwd)"
DIR="$ARBOR_SERVER_DIR"
PORT="${ARBOR_PORT:-25703}"
source "$ARBOR_REPO/scripts/test-server-lib.sh"

arbor_port_free "$PORT" || { echo "port $PORT is in use; set ARBOR_PORT" >&2; exit 1; }
arbor_prepare_dir "$DIR" "$PORT" 1
rm -f "$DIR"/mods/*.jar
cp "$HERE/build/libs/mailboxes.jar" "$DIR/mods/"
if [ -n "${MAILBOXES_TEST_REQUIRES_ARBOR:-}" ]; then
  # Only for testing against an unreleased arbor checkout whose version is below requires-arbor: the copy in
  # the test server's mods/ gets that value; build/libs/mailboxes.jar is untouched.
  OV="$DIR/requires-override"; mkdir -p "$OV"
  sed "s/^requires-arbor=.*/requires-arbor=$MAILBOXES_TEST_REQUIRES_ARBOR/" "$HERE/resources/arbor-mod.properties" > "$OV/arbor-mod.properties"
  "$JAVA_HOME/bin/jar" uf "$DIR/mods/mailboxes.jar" -C "$OV" arbor-mod.properties
  echo "NOTE: test copy of mailboxes.jar has requires-arbor=$MAILBOXES_TEST_REQUIRES_ARBOR (real jar: 0.7.0)"
fi

# the probe: a second mod that depends on mailboxes and uses its service
PROBE="$DIR/probe-build"; mkdir -p "$PROBE/classes"
API_JAR="$(ls "$ARBOR_REPO"/api/build/libs/api-*.jar | head -1)"
"$JAVA_HOME/bin/javac" --release 21 -d "$PROBE/classes" -cp "$API_JAR:$HERE/build/libs/mailboxes.jar" "$HERE/scripts/probe/dev/p/ProbeMod.java"
mkdir -p "$PROBE/classes/META-INF/services"
echo dev.p.ProbeMod > "$PROBE/classes/META-INF/services/dev.danielstephenson.arbor.api.ArborMod"
cp "$HERE/scripts/probe/arbor-mod.properties" "$PROBE/classes/"
"$JAVA_HOME/bin/jar" cf "$DIR/mods/mbx-probe.jar" -C "$PROBE/classes" .

export ARBOR_AGENT="$ARBOR_REPO/build/jars/arbor-agent.jar"
bot() { # name seconds "command": the bot joins, runs one command, leaves (output printed and kept)
  python3 -I "$ARBOR_REPO/scripts/join_bot.py" "$PORT" "$1" "$2" "--run=$3" > "bot-$1.log" 2>&1 || true
  echo "## $1: /$3"; cat "bot-$1.log"; sleep 5
}
cd "$DIR"
trap arbor_cleanup EXIT

echo "---- run 1: send to an offline player, then crash the server"
start_server console.log
wait_for '2 mod(s) loaded' 60
wait_for 'loaded: /mail (send, list, read, delete)' 60
wait_for 'Done (' 240
wait_for 'probe: BobBot is not known yet' 10
bot BobBot 9 "mail list"
expect 'got reply: .*Your mailbox is empty' bot-BobBot.log "empty mailbox reply"
wait_for 'BobBot left the game' 40
bot AliceBot 9 "mail send BobBot hello Bob, this is Alice"
expect 'got reply: .*Sent to BobBot' bot-AliceBot.log "the sent reply"
wait_for 'AliceBot sent a message to BobBot' 10
wait_for 'AliceBot left the game' 40
bot AliceBot 9 "mail send Nobody hi"
expect 'got reply: .*No player called Nobody' bot-AliceBot.log "unknown recipient refused"
wait_for 'AliceBot left the game' 40
# tab completion of the recipient: players the server has seen (BobBot is offline now), filtered by the typed prefix
python3 -I "$ARBOR_REPO/scripts/join_bot.py" "$PORT" AliceBot 9 "--suggest=mail send B" > bot-AliceBot-suggest.log 2>&1 || true
cat bot-AliceBot-suggest.log; sleep 5
expect 'bot: suggestions: BobBot$' bot-AliceBot-suggest.log "recipient tab completion offers the offline BobBot"
wait_for 'AliceBot left the game' 40
bot AliceBot 9 "mail send AliceBot note to self"
expect 'got reply: .*cannot send a message to yourself' bot-AliceBot.log "self-send refused"
echo "kill -9 $PID (a crash, no clean save)"
kill -9 "$PID"; wait "$PID" 2>/dev/null || true
exec 3>&-; rm -f console.in; PID=""
find arbor-data -type f | sort

echo "---- run 2: same data after the crash"
start_server console2.log
wait_for 'Done (' 240
wait_for 'probe: service result DELIVERED, BobBot unread now 2' 20
bot BobBot 12 "mail list unread"
expect 'got reply: .*You have 2 unread messages' bot-BobBot.log "unread notice on join"
expect 'got reply: .*#1 \[NEW\] from AliceBot: hello Bob' bot-BobBot.log "listed #1"
expect 'got reply: .*#2 \[NEW\] from ProbeMod: hello via the service' bot-BobBot.log "listed #2 (from the service)"
wait_for 'told BobBot about 2 unread' 5
wait_for 'BobBot left the game' 40
bot BobBot 9 "mail help"
expect 'got reply: .*/mail send <player> <text>' bot-BobBot.log "help text"
bot BobBot 9 "mail unread"
expect 'got reply: .*Unread messages \(2\)' bot-BobBot.log "/mail unread literal"
bot BobBot 9 "mail read 1"
expect 'got reply: .*Message #1 from AliceBot' bot-BobBot.log "read header"
expect 'got reply: .*hello Bob, this is Alice' bot-BobBot.log "read text"
expect 'got reply: .*\[Reply\]' bot-BobBot.log "reply/delete buttons in chat"
bot BobBot 9 "mail list unread"
expect 'got reply: .*#2 \[NEW\]' bot-BobBot.log "#2 still unread"
if grep -q '#1 \[NEW\]' bot-BobBot.log; then echo "#1 is still unread" >&2; exit 1; fi
# Bare /mail on a client without Arbor shows the game's own dialog (Player.showDialog): the vanilla-protocol bot reads the
# dialog packet and answers it like the game would (custom click action with the input values): read #1, reply, send.
python3 -I "$ARBOR_REPO/scripts/join_bot.py" "$PORT" BobBot 16 --dialog '--run=mail' \
  '--answer-dialog=0:message=1|0:|0:to=AliceBot;message=Thanks Alice, got it' > bot-BobBot.log 2>&1 || true
cat bot-BobBot.log
expect 'bot: dialog title=Mailbox body=\[.2 messages, 1 unread. Pick one to read..\] inputs=message:[a-z:_]*single_option buttons=Read,New message,Close' bot-BobBot.log "bare /mail shows the inbox as a dialog"
expect 'bot: dialog title=Message #1 from AliceBot .*hello Bob, this is Alice.* buttons=Reply,Delete,Back' bot-BobBot.log "the message dialog"
expect 'bot: dialog title=New message .*inputs=to:[a-z:_]*text,message:[a-z:_]*text buttons=Send,Cancel' bot-BobBot.log "the compose dialog"
expect 'bot: dialog title=Mailbox body=\[.Sent to AliceBot' bot-BobBot.log "the inbox again after sending"
wait_for 'BobBot read message #1 from AliceBot (dialog)' 10
wait_for 'BobBot sent a message to AliceBot' 10
wait_for 'BobBot left the game' 40
sleep 5
bot AliceBot 9 "mail list"
expect 'got reply: .*from BobBot: Thanks Alice, got it' bot-AliceBot.log "the message written in the dialog arrived"
if [ "$(grep -c 'dialog: dropped an answer' console2.log)" != 0 ]; then echo "a dialog answer was dropped" >&2; exit 1; fi
bot BobBot 7 "mail delete 1 confirm"
expect 'got reply: .*Nothing to confirm' bot-BobBot.log "confirm without a request deletes nothing"
bot BobBot 7 "mail delete 1"
expect 'got reply: .*Delete message #1 from AliceBot' bot-BobBot.log "delete asks first"
bot BobBot 7 "mail list"
expect 'got reply: .*#1 ' bot-BobBot.log "#1 still there after only asking"
bot BobBot 7 "mail delete 1"
bot BobBot 7 "mail delete 1 confirm"
expect 'got reply: .*Deleted message #1' bot-BobBot.log "delete reply after confirm"
bot BobBot 9 "mail list"
expect 'got reply: .*#2 ' bot-BobBot.log "#2 remains"
if grep -q 'from AliceBot: hello' bot-BobBot.log; then echo "#1 survived delete" >&2; exit 1; fi
bot BobBot 7 "mail delete 1"
expect 'got reply: .*You have no message #1' bot-BobBot.log "double delete refused"
bot AliceBot 9 "mail send bobbot lower-case name, BobBot is offline"
expect 'got reply: .*Sent to bobbot' bot-AliceBot.log "offline send by a case-insensitive name after the crash"
stop_server
grep -E 'mailboxes|probe' console2.log | grep -v hooked | head -30
trap - EXIT
