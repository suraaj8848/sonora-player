# Sonora may be running with its window hidden. It saves and quits, so that no program keeps running from replaced files.
pids=$(pgrep -f '^/opt/sonora/bin/sonora' || true)
if [ -n "$pids" ]; then
    kill $pids 2>/dev/null || true
    for i in 1 2 3 4 5 6 7 8 9 10; do pgrep -f '^/opt/sonora/bin/sonora' > /dev/null || break; sleep 0.5; done
    pkill -KILL -f '^/opt/sonora/bin/sonora' || true
fi
