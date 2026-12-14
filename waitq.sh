#!/usr/bin/env bash
# waitq.sh <queue output file> <lines wanted>: return when the queue has printed that many
# result lines, or has exited; at most 9.5 minutes per call.
f=$1; n=$2; end=$((SECONDS+570))
while [ $SECONDS -lt $end ]; do
  c=$(grep -c '^#' "$f" 2>/dev/null || echo 0)
  if [ "$c" -ge "$n" ] || ! pgrep -f "queue.sh" >/dev/null; then tail -c 3500 "$f"; exit 0; fi
  sleep 20
done
echo "still running: $(grep -c '^#' "$f") results; $(python3 /home/claude/harness/build.py spend)"
