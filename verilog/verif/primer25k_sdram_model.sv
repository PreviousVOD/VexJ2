`timescale 1ns/1ps

// One independent x16 rank of the Sipeed module. Check the BL1/CAS3 commands
// and timing at the pins, including DQM's two-clock read latency.
module primer25k_sdram_model #(parameter int CLOCK_HZ = 32000000) (
    input wire clk, reset_button, cs_n,
    input wire [2:0] cmd, input wire [12:0] addr, input wire [1:0] ba, dqm,
    inout wire [15:0] dq
);
    bit [15:0] memory [bit [23:0]];
    bit [3:0] opened;
    bit [12:0] row [4];
    wire [23:0] location = {ba, row[ba], addr[8:0]};
    bit [23:0] pipeline [2];
    bit [1:0] reads;
    bit [1:0] mask1, drive;
    bit [15:0] data_out;
    assign dq[7:0]  = drive[0] ? data_out[7:0]  : 8'bz;
    assign dq[15:8] = drive[1] ? data_out[15:8] : 8'bz;

    int cycle, last_refresh, next_command, refresh_count;
    int next_precharge [4], next_activate [4], next_column [4];
    bit precharged, initialized;
    always @(posedge clk) begin
        cycle <= cycle + 1;
        reads <= {reads[0], !cs_n && cmd == 3'b101};
        pipeline[0] <= location;
        pipeline[1] <= pipeline[0];
        mask1 <= dqm;
        // Winbond Fig. 11.1 launches Q after READ+2, valid at READ+3.
        // W9825G6KH-6 CL3 maximum clock-to-data and output-disable delay.
        drive <= #5 reads[1] ? ~mask1 : 2'b00;
        if (reads[1]) data_out <= #5 memory[pipeline[1]];
        if (reset_button) begin
            // A warm reset restarts the controller with the physical RAM intact.
            initialized <= 0;
            precharged <= 0;
            refresh_count <= 0;
            cycle <= 0;
            reads <= 0;
            drive <= 0;
            next_command <= 0;
            opened <= 0;
            for (int i = 0; i < 4; ++i) begin
                next_activate[i] <= 0;
                next_precharge[i] <= 0;
            end
        end else begin
            if (initialized && cycle - last_refresh > CLOCK_HZ / 128000)
                $fatal(1, "%m missed the rank refresh deadline");
            if (!cs_n && cmd != 3'b111) begin
                if (cycle < next_command) $fatal(1, "%m command before tRFC/tMRD expired");
                case (cmd)
                    3'b010: begin // PRECHARGE, optionally all banks
                        if (!precharged && (!addr[10] || cycle < CLOCK_HZ / 5000))
                            $fatal(1, "%m invalid first precharge");
                        for (int i = 0; i < 4; ++i)
                            if (addr[10] || ba == i[1:0]) begin
                                if (cycle < next_precharge[i]) $fatal(1, "%m early precharge");
                                opened[i] <= 0;
                                next_activate[i] <= cycle + 1;
                            end
                        precharged <= 1;
                    end
                    3'b001: begin // AUTO REFRESH
                        if (!precharged || opened != 0) $fatal(1, "%m invalid refresh");
                        if (!initialized) refresh_count <= refresh_count + 1;
                        last_refresh <= cycle;
                        next_command <= cycle + 2;
                    end
                    3'b000: begin // LOAD MODE
                        if (refresh_count < 8 || addr != 13'h030 || ba != 0)
                            $fatal(1, "%m invalid mode or initialization");
                        initialized <= 1;
                        next_command <= cycle + 2;
                    end
                    3'b011: begin // ACTIVE
                        if (!initialized || opened[ba] || cycle < next_activate[ba])
                            $fatal(1, "%m invalid activate");
                        opened[ba] <= 1;
                        row[ba] <= addr;
                        next_precharge[ba] <= cycle + 2;
                        next_column[ba] <= cycle + 1;
                    end
                    3'b100, 3'b101: begin
                        if (!opened[ba] || addr[10] || cycle < next_column[ba])
                            $fatal(1, "%m invalid column command");
                        if (cmd == 3'b100) begin
                            if (!dqm[0]) memory[location][7:0] = dq[7:0];
                            if (!dqm[1]) memory[location][15:8] = dq[15:8];
                            next_precharge[ba] <= cycle + 2;
                        end
                    end
                    default: $fatal(1, "%m unsupported SDR command %b", cmd);
                endcase
            end
        end
    end
endmodule
