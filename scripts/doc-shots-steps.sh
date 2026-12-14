# Steps for the README screenshots (docs/media/). Sourced by arbor's scripts/run-test-client.sh once the
# player (ArborDev) is in the world. A second player, AliceBot, joins through arbor's scripts/join_bot.py.
#
#   ./check.sh builds build/libs/mailboxes.jar first (ARBOR_SKIP_SERVER=1 stops after the build); then:
#   JAVA_HOME=<jdk 25> MC_SERVER_JAR=<server.jar> ARBOR_SHOTS=<empty folder> \
#     ARBOR_SERVER_MODS="$PWD/build/libs/mailboxes.jar" ARBOR_CLIENT_STEPS=$PWD/scripts/doc-shots-steps.sh \
#     <arbor checkout>/scripts/run-test-client.sh
#   Crop each shot: convert in.png -crop 854x480+85+80 +repage -strip out.png
echo "op ArborDev" >&3
sleep 12   # the join toast fades
say() { # type a chat command and send it
  client_key t; sleep 1
  xdotool type --delay 40 "$1"; sleep 0.5
  client_key Return
}
bot() { python3 -I "$REPO/scripts/join_bot.py" "$PORT" "$1" "$2" "--run=$3" > "$SHOTS/bot-$1.log" 2>&1 || true; }

bot AliceBot 8 "mail send ArborDev Welcome to the server! The shop is at spawn."
bot AliceBot 8 "mail send ArborDev Meet me at the mine at noon."
# Third mail: shoot the notice while it arrives
bot AliceBot 12 "mail send ArborDev Bring a pickaxe." &
BOT=$!
wait_for 'AliceBot sent a message to ArborDev' 30
sleep 2
client_shot m1-notice
wait $BOT || true
sleep 6
say "/mail list"; sleep 2
client_shot m2-list
sleep 12
say "/mail read 1"; sleep 2
client_shot m3-read
sleep 12
say "/mail list unread"; sleep 2
client_shot m4-list-unread
sleep 12
say "/mail send AliceBot See you at noon!"; sleep 2
client_shot m5-send
sleep 12
say "/mail send Nobody hi"; sleep 2
client_shot m6-unknown-player
sleep 12
say "/mail delete 1"; sleep 2
say "/mail delete 1 confirm"; sleep 2
client_shot m7-delete
echo "STEPS: mailboxes shots done"
