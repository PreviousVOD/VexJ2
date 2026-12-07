`timescale 1ns/1ps

// Native-port model for boot firmware and AHB accesses. ISE implements the PHY.
module ddr3 (
    input wire c3_sys_clk, c3_sys_rst_i,
    output reg c3_clk0 = 0,
    output wire c3_rst0, c3_calib_done,
    inout wire [15:0] mcb3_dram_dq,
    inout wire mcb3_dram_dqs, mcb3_dram_dqs_n, mcb3_dram_udqs, mcb3_dram_udqs_n,
    inout wire mcb3_rzq, mcb3_zio,
    output wire [13:0] mcb3_dram_a,
    output wire [2:0] mcb3_dram_ba,
    output wire mcb3_dram_ras_n, mcb3_dram_cas_n, mcb3_dram_we_n, mcb3_dram_cke,
    output wire mcb3_dram_odt, mcb3_dram_reset_n, mcb3_dram_dm, mcb3_dram_udm,
    output wire mcb3_dram_ck, mcb3_dram_ck_n,
    input wire c3_p0_cmd_clk, c3_p0_wr_clk, c3_p0_rd_clk,
    input wire c3_p0_cmd_en, c3_p0_wr_en, c3_p0_rd_en,
    input wire [2:0] c3_p0_cmd_instr,
    input wire [5:0] c3_p0_cmd_bl,
    input wire [29:0] c3_p0_cmd_byte_addr,
    input wire [3:0] c3_p0_wr_mask,
    input wire [31:0] c3_p0_wr_data,
    output reg [31:0] c3_p0_rd_data,
    output reg c3_p0_rd_empty = 1,
    output wire c3_p0_cmd_full, c3_p0_wr_full, c3_p0_wr_error, c3_p0_rd_error
);
    reg [31:0] memory [bit [25:0]];
    reg [7:0] cycles = 0;
    reg calibrated = 0;
    wire [25:0] addr = c3_p0_cmd_byte_addr[27:2];

    always @(posedge c3_sys_clk) c3_clk0 <= ~c3_clk0;
    assign c3_rst0 = c3_sys_rst_i;
    assign c3_calib_done = calibrated;
    assign c3_p0_cmd_full = cycles[2:0] == 3;
    assign c3_p0_wr_full = cycles[2:0] == 6;
    assign c3_p0_rd_error = 0;
    assign c3_p0_wr_error = 0;

    always @(posedge c3_p0_cmd_clk) begin
        if (c3_rst0) begin
            cycles <= 0;
            calibrated <= 0;
            c3_p0_rd_empty <= 1;
        end else begin
            cycles <= cycles + 1'b1;
            if (&cycles) calibrated <= 1;
            if (c3_p0_rd_en) begin
                if (c3_p0_rd_empty) $fatal(1, "MCB read FIFO underflow");
                c3_p0_rd_empty <= 1;
            end
            if (c3_p0_cmd_en) begin
                if (!calibrated || c3_p0_cmd_full || c3_p0_cmd_bl != 0 ||
                    c3_p0_cmd_byte_addr[1:0] != 0 || c3_p0_cmd_byte_addr[29:28] != 0)
                    $fatal(1, "Invalid MCB command");
                case (c3_p0_cmd_instr)
                    0: begin
                        if (!c3_p0_wr_en || c3_p0_wr_full) $fatal(1, "MCB write FIFO mismatch");
                        for (int lane = 0; lane < 4; lane++)
                            if (!c3_p0_wr_mask[lane])
                                memory[addr][lane*8+:8] = c3_p0_wr_data[lane*8+:8];
                    end
                    1: begin
                        if (!c3_p0_rd_empty) $fatal(1, "Unread MCB data");
                        c3_p0_rd_data <= memory[addr];
                        c3_p0_rd_empty <= 0;
                    end
                    default: $fatal(1, "Unexpected MCB opcode");
                endcase
            end
        end
    end
endmodule

module atk_s6_pro_boot;
    reg clk = 0;
    reg reset_n = 0;
    wire [3:0] led;

    j2_atk_s6_pro dut(.sys_clk(clk), .sys_rst_n(reset_n), .uart_rxd(1'b1), .uart_txd(), .led(led));
    always #10 clk = ~clk;

    initial begin
        #6000 reset_n = 1;
        wait (led === 4'b0001);
        @(negedge clk);
        reset_n = 0;
        wait (led === 4'b0000);
        #200 reset_n = 1;
        wait (led === 4'b0001);
        for (int i = 1; i <= 4; i++) begin
            @(led);
            if (led !== (4'b0001 << (i % 4)))
                $fatal(1, "Unexpected LED pattern %b after step %0d", led, i);
        end
        $display("PASS: ATK boot, reset and LED rotation");
        $finish;
    end

    initial begin
        repeat (2000) #1ms;
        $fatal(1, "Timed out waiting for LED rotation");
    end
endmodule
