#!/usr/bin/env bash
# Starts the worker's LLM (llama-server) in the background unless something already answers on its port.
# Run by the worker's bootRun (Gradle task startLlm); stop it with stop.sh (task stopLlm).
# Machine-specific paths live in llm.env next to this script (copy llm.env.example). Without it, nothing is
# started and the worker runs without an LLM (suggestions unjudged).
set -euo pipefail

dir="$(cd "$(dirname "$0")" && pwd)"
if [ ! -f "$dir/llm.env" ]; then
	echo "LLM: no infra/llm/llm.env, not starting llama-server (copy llm.env.example to enable it)"
	exit 0
fi
. "$dir/llm.env"

port="${LLM_PORT:-8090}"
log="$dir/llama-server.log"
pidfile="$dir/llama-server.pid"

health() { curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$port/health" || true; }

# 200 = ready, 503 = still loading the model.
wait_ready() {
	local deadline=$((SECONDS + ${LLM_START_TIMEOUT:-180}))
	while [ $SECONDS -lt $deadline ]; do
		[ "$(health)" = 200 ] && return 0
		if [ -n "${1:-}" ] && ! kill -0 "$1" 2>/dev/null; then
			echo "LLM: llama-server exited while starting; last lines of $log:"
			tail -n 20 "$log"
			return 1
		fi
		sleep 0.5
	done
	echo "LLM: llama-server not ready after ${LLM_START_TIMEOUT:-180}s, see $log"
	return 1
}

case "$(health)" in
	200) echo "LLM: llama-server already running on port $port"; exit 0 ;;
	503) echo "LLM: llama-server on port $port is loading"; wait_ready || true; exit 0 ;;
	000) ;;
	*) echo "LLM: port $port is taken by something that is not llama-server, not starting it"; exit 0 ;;
esac

for f in "$LLM_SERVER_BIN" "$LLM_MODEL_FILE"; do
	if [ ! -f "$f" ]; then
		echo "LLM: $f does not exist (check infra/llm/llm.env), not starting llama-server"
		exit 0
	fi
done

# Speed: every layer on the GPU, flash attention, one slot (the worker asks one question at a time, so the
# whole context goes to it and the shared prompt prefix stays cached). Larger -ub or n-gram drafting measured
# no faster on the RTX 3060; answers are short, so prompt processing dominates.
# No reasoning: -rea off, budget 0 and enable_thinking=false in the template (the worker sends that too).
# Prebuilt binaries (such as a fork's) may need the libraries next to them.
export LD_LIBRARY_PATH="$(dirname "$LLM_SERVER_BIN")${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
setsid nohup "$LLM_SERVER_BIN" \
	-m "$LLM_MODEL_FILE" --alias local \
	--host 127.0.0.1 --port "$port" \
	-ngl 99 -fa on -c "${LLM_CTX:-16384}" -np 1 \
	-rea off --reasoning-budget 0 --chat-template-kwargs '{"enable_thinking":false}' \
	--no-webui \
	>"$log" 2>&1 </dev/null &
pid=$!
echo "$pid" >"$pidfile"
echo "LLM: starting llama-server (pid $pid, port $port, model $(basename "$LLM_MODEL_FILE")), log $log"
if wait_ready "$pid"; then
	echo "LLM: ready"
else
	rm -f "$pidfile"
fi
