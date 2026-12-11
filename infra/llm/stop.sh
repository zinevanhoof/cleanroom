#!/usr/bin/env bash
# Stops the llama-server that start.sh started.
set -euo pipefail

dir="$(cd "$(dirname "$0")" && pwd)"
pidfile="$dir/llama-server.pid"
if [ -f "$pidfile" ] && kill "$(cat "$pidfile")" 2>/dev/null; then
	echo "LLM: stopped llama-server (pid $(cat "$pidfile"))"
else
	echo "LLM: no llama-server started by start.sh is running"
fi
rm -f "$pidfile"
