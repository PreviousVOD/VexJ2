#!/usr/bin/env bash
set -e
# The default installer layout has ISE and the versioned Vivado tree side by side.
vivado_home=${VIVADO_HOME:-/home/imi415/Softwares/Tools/Xilinx/2025.2/Vivado}
ise_home=${ISE_HOME:-"$(dirname "$(dirname "$vivado_home")")/ISE/14.7/ISE_DS"}
if [[ ! -r "$ise_home/settings64.sh" ]]; then
    echo "Set ISE_HOME to the ISE_DS directory containing settings64.sh" >&2
    exit 1
fi
host_tcl=$(command -v tclsh)
export J2_HOST_LD_LIBRARY_PATH=${LD_LIBRARY_PATH:-}
source "$ise_home/settings64.sh" "$ise_home"
exec "$host_tcl" "$@"
