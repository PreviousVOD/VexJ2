// Simulation-only observation of instructions selected by the running application.
module isa_coverage(input clk, reset, admit, input [31:0] pc, input [15:0] opcode);
    string path;
    integer log_file = 0;
    bit [31:0] entry_pc;
    bit started;
    bit seen[65536];

    initial begin
        if ($value$plusargs("isa_coverage=%s", path)) begin
            if (!$value$plusargs("isa_entry=%h", entry_pc))
                $fatal(1, "missing application entry for ISA coverage");
            log_file = $fopen(path, "w");
            if (!log_file) $fatal(1, "cannot open ISA coverage file");
        end
    end

    always @(posedge clk) begin
        if (reset) started <= 0;
        else if (log_file && admit && (started || pc == entry_pc)) begin
            started <= 1;
            if (!seen[opcode]) begin
                seen[opcode] <= 1;
                $fdisplay(log_file, "%04x", opcode);
            end
        end
    end

    final if (log_file) $fclose(log_file);
endmodule

bind J2Core isa_coverage application_coverage(
    .clk(clk24), .reset(coreReset),
    .admit(J2SchedulePlugin_allocation_port_advance && J2DecodePlugin_allocation_port_startInstruction
           && !J2DebugPlugin_allocation_port_hold && J2FetchPlugin_allocation_port_legal
           && !J2FetchPlugin_allocation_port_fault),
    .pc(J2FetchPlugin_allocation_port_pc), .opcode(J2FetchPlugin_allocation_port_opcode)
);
