source $::env(J2_FPGA_CONFIG)
set output_mhz [expr {round(1000.0 / $board_soc_clock_period)}]
create_project -name clock_ip -dir [pwd] -pn GW5A-LV25MG121NC1/I0 -device_version B -force
create_ipc -name clock_plladv -module_name primer25k_pll -dir . -force
set pll [get_ips primer25k_pll]
set_property -dict [list CONFIG.CLKIN_FREQ 50 CONFIG.CLKOUT0_FREQ $output_mhz CONFIG.LOCK_EN true] $pll
generate_target $pll
