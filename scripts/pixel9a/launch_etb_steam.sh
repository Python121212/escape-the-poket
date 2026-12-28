#!/usr/bin/env bash
# Escape the Poket - Pixel 9a (Mali-G715 / ~4GB free RAM) Steam Multiplayer Launch Script
set -euo pipefail

export BOX64_DYNAREC=1
export BOX64_DYNAREC_BIGBLOCK=1
export BOX64_DYNAREC_SAFEFLAGS=1
export BOX64_DYNAREC_FASTNAN=1
export BOX64_DYNAREC_FASTROUND=1
export BOX64_DYNAREC_X87DOUBLE=0
export BOX64_LOG=0

export DXVK_ASYNC=1
export DXVK_STATE_CACHE=1
export DXVK_HUD=fps
export WINEESYNC=1
export WINEFSYNC=0
export WINEDEBUG=-all
export STAGING_SHARED_MEMORY=1
export PULSE_LATENCY_MSEC=60

STEAM_APP_ID=1943950
wine steam.exe -silent -no-browser -nobigpicture -nofriendsui -no-overlay -noreactlogin \
  -applaunch "$STEAM_APP_ID" -dx11 -windowed -ResX=854 -ResY=480
