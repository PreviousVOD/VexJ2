#!/usr/bin/env bash
set -eu
export GOWIN_HOME=${GOWIN_HOME:-/home/imi415/Softwares/Tools/Gowin}
if [[ $J2_FPGA_ACTION == program ]]; then
    exec tclsh "$@"
fi

# The bundled Qt libraries require the host FreeType on current Linux systems.
if [[ -r /lib/x86_64-linux-gnu/libfreetype.so.6 ]]; then
    export LD_PRELOAD=/lib/x86_64-linux-gnu/libfreetype.so.6${LD_PRELOAD:+:$LD_PRELOAD}
fi
export LD_LIBRARY_PATH="$GOWIN_HOME/IDE/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
export QT_QPA_PLATFORM=${QT_QPA_PLATFORM:-offscreen}
export XDG_CACHE_HOME="$PWD/.cache"
exec "$GOWIN_HOME/IDE/bin/gw_sh" "$@"
