set use_pll 1
if {[info exists ::env(J2_USE_PLL)]} { set use_pll $::env(J2_USE_PLL) }
set generator j2.Generate_TangPrimerUdi
set top j2_tang_primer_udi
set report_dir build/tang-primer-udi/reports
set project_file j2_tang_primer_udi.al
set adc_file j2_tang_primer_udi.adc
set sdc_template j2_tang_primer_udi.sdc.in

source [file join $::env(J2_FPGA_TOOLS) anlogic.tcl]
fpga_run
