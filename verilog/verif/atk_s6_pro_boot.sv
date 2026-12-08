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

// Model the MIG reference clock feeding the fabric DCM and its lock delay.
module DCM_CLKGEN #(parameter real CLKIN_PERIOD = 40.0,
    parameter int CLKFX_MULTIPLY = 32, CLKFX_DIVIDE = 25)
    (input wire CLKIN, RST, FREEZEDCM, PROGCLK, PROGDATA, PROGEN,
     output reg CLKFX = 0, output wire LOCKED);
    reg [3:0] settling = 0;
    always @(posedge CLKIN or posedge RST)
        if (RST) settling <= 0;
        else if (!(&settling)) settling <= settling + 1'b1;
    assign LOCKED = &settling;
    always #(CLKIN_PERIOD * CLKFX_DIVIDE / (2.0 * CLKFX_MULTIPLY)) CLKFX = !CLKFX;
endmodule

// Board boot simulation. reset-sim checks the EDK sequencer and the board wrapper.
module atk_system_reset(input wire clk, reset_n, locked, output wire reset);
    reg [7:0] startup = '1;
    wire request = !reset_n || !locked;
    always @(posedge clk or posedge request)
        if (request) startup <= '1;
        else startup <= startup >> 1;
    assign reset = startup[0];
endmodule

module BUFG(input wire I, output wire O);
    assign O = I;
endmodule

module IOBUF(input wire I, T, output wire O, inout wire IO);
    assign IO = T ? 1'bz : I;
    assign O = IO;
endmodule

module atk_s6_pro_boot;
    reg clk = 0;
    reg reset_n = 0;
    wire [2:0] led;
    wire cs_n, sck, tx;
    tri1 iic1_scl, iic1_sda;
    bit eeprom_drive_low;
    assign iic1_sda = eeprom_drive_low ? 1'b0 : 1'bz;
    bit booted;
    wire [3:0] dq;
    spi_nor_boot_model #(.JEDEC_ID(24'hef4018)) flash(.cs_n(cs_n), .clk(sck), .dq(dq));

    j2_atk_s6_pro dut(.sys_clk(clk), .sys_rst_n(reset_n), .uart_rxd(1'b1), .uart_txd(tx), .led(led),
        .flash_cs_n(cs_n), .flash_clk(sck), .flash_dq(dq), .iic1_scl(iic1_scl), .iic1_sda(iic1_sda));
    always #10 clk = ~clk;

    // Respond to the diagnostic's 24C64 current-address read at the physical pads.
    initial forever begin
        logic [7:0] address;
        localparam logic [7:0] EEPROM_BYTE = 8'h5a;
        @(negedge iic1_sda);
        if (iic1_scl !== 1'b1) $fatal(1, "Missing IIC1 START");
        repeat (8) begin
            @(posedge iic1_scl);
            address = {address[6:0], iic1_sda};
        end
        if (address !== 8'ha1) $fatal(1, "Unexpected IIC1 address %h", address);
        @(negedge iic1_scl);
        eeprom_drive_low = 1;
        for (int bit_no = 7; bit_no >= 0; bit_no--) begin
            @(negedge iic1_scl);
            eeprom_drive_low = !EEPROM_BYTE[bit_no];
        end
        @(negedge iic1_scl);
        eeprom_drive_low = 0;
        @(posedge iic1_scl);
        if (iic1_sda !== 1'b1) $fatal(1, "Missing final IIC1 NACK");
        @(posedge iic1_sda);
        if (iic1_scl !== 1'b1) $fatal(1, "Missing IIC1 STOP");
    end

    // Observe the production ROM and ISA payload through the board UART.
    initial begin
        string line = "";
        bit eeprom_value_ok;
        byte value;
        localparam time BIT_PERIOD = 1s / 19200;
        forever begin
            @(negedge tx);
            #(BIT_PERIOD / 2);
            for (int i = 0; i < 8; i++) begin
                #(BIT_PERIOD);
                value[i] = tx;
            end
            #(BIT_PERIOD);
            if (tx !== 1) $fatal(1, "Invalid UART stop bit");
            if (value == 10) begin
                $display("%s", line);
                $fflush();
                if (line == "Booting XIP image") booted = 1;
                if (line == "IIC1 EEPROM byte: 5a") eeprom_value_ok = 1;
                if (line == "IIC1 EEPROM read failed") $fatal(1, "IIC1 EEPROM diagnostic failed");
                if (line == "IIC1 EEPROM read passed") begin
                    if (!eeprom_value_ok) $fatal(1, "Unexpected IIC1 EEPROM data");
                    eeprom_value_ok = 0;
                end
                if ($test$plusargs("isa") && line == "XIP CPU tests passed") begin
                    if (!booted) $fatal(1, "Missing ROM handoff");
                    $display("PASS: ATK ISA payload from configuration flash");
                    $finish;
                end
                line = "";
            end else if (value != 13) line = {line, value};
        end
    end

    initial begin
        #6000 reset_n = 1;
        if (!$test$plusargs("isa")) begin
            wait (led === 3'b001);
            if (!booted) $fatal(1, "Missing ROM handoff before DDR test");
            #2ms; // Let the final UART character drain before pressing reset.
            @(negedge clk);
            reset_n = 0;
            wait (led === 3'b000);
            #200 reset_n = 1;
            wait (led === 3'b001);
            for (int i = 1; i <= 3; i++) begin
                @(led);
                if (led !== (3'b001 << (i % 3)))
                    $fatal(1, "Unexpected LED pattern %b after step %0d", led, i);
            end
            $display("PASS: ATK ROM boot from flash +1 MiB, DDR3 test and three-LED rotation across reset");
            $finish;
        end
    end

    initial begin
        repeat (8000) #1ms;
        $fatal(1, "Timed out waiting for the flash payload");
    end
endmodule
