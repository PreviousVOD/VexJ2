`timescale 1ns/1ps

// Model the selected PLL output and its delayed lock indication.
`ifndef PRIMER25K_CLOCK_HZ
`define PRIMER25K_CLOCK_HZ 32000000
`endif
module primer25k_pll(input wire clkin, mdclk, output reg clkout0 = 0, output wire lock);
    reg [5:0] settling = 0;
    initial begin
        @(posedge clkin);
        forever #(500000000.0 / `PRIMER25K_CLOCK_HZ) clkout0 = ~clkout0;
    end
    always @(posedge mdclk) if (!(&settling)) settling <= settling + 1'b1;
    assign lock = &settling;
endmodule

module tang_primer_25k_boot;
    localparam time BIT_PERIOD = 1s / 19200;
    reg clk = 0;
    reg reset_button = 0;
    reg rx = 1;
    wire tx;

    wire flash_cs_n, flash_clk;
    wire [3:0] flash_dq;
    tri1 scl, sda;
    primer25k_flash_model flash(.cs_n(flash_cs_n), .clk(flash_clk), .dq(flash_dq));
    wire [7:0] led_n;
    wire sd_clk, rank;
    wire [2:0] command;
    wire [12:0] addr;
    wire [1:0] ba, dqm;
    wire [15:0] dq;
    for (genvar i = 0; i < 2; i++) begin : ranks
        primer25k_sdram_model #(.CLOCK_HZ(`PRIMER25K_CLOCK_HZ)) ram(.clk(sd_clk), .reset_button(reset_button), .cs_n(rank != i),
            .cmd(command), .addr(addr), .ba(ba), .dqm(dqm), .dq(dq));
    end

    j2_tang_primer_25k dut(.sys_clk(clk), .reset_button(reset_button),
        .flash_cs_n(flash_cs_n), .flash_clk(flash_clk), .flash_dq(flash_dq), .i2c_scl(scl), .i2c_sda(sda),
        .pmod_led_n(led_n), .user_button(1'b0), .uart_rxd(rx), .uart_txd(tx),
        .sdram_clk(sd_clk), .sdram_rank(rank), .sdram_ras_n(command[2]), .sdram_cas_n(command[1]),
        .sdram_we_n(command[0]), .sdram_addr(addr), .sdram_ba(ba), .sdram_dqm(dqm), .sdram_dq(dq));
    always #10 clk = ~clk;

    logic [31:0] app_entry;
    bit entered_app;
    initial if (!$value$plusargs("entry=%h", app_entry)) $fatal(1, "Missing application entry");
    always @(posedge dut.pll_clkout0)
        if (!dut.controller_io_reset && dut.soc_platform.cpu_io_ibus_address_HTRANS[1] &&
            dut.soc_platform.matrix_io_managers_0_HREADY &&
            dut.soc_platform.cpu_io_ibus_address_HADDR[31:2] == app_entry[31:2])
            entered_app <= 1;

    task automatic receive_byte(output byte received);
        @(negedge tx);
        #(BIT_PERIOD / 2);
        if (tx !== 0) $fatal(1, "Invalid start bit");
        for (int i = 0; i < 8; ++i) begin
            #(BIT_PERIOD);
            received[i] = tx;
        end
        #(BIT_PERIOD);
        if (tx !== 1) $fatal(1, "Invalid UART stop bit");
    endtask

    task automatic expect_text(input string msg);
        byte received;
        for (int i = 0; i < msg.len(); ++i) begin
            receive_byte(received);
            if (received !== msg[i]) $fatal(1, "UART expected %02x, received %02x in %s", msg[i], received, msg);
        end
    endtask

    task automatic send_byte(input byte data);
        rx = 0;
        #(BIT_PERIOD);
        for (int i = 0; i < 8; ++i) begin
            rx = data[i];
            #(BIT_PERIOD);
        end
        rx = 1;
        #(BIT_PERIOD);
    endtask

    task automatic warm_reset;
        @(negedge clk);
        reset_button = 1;
        repeat (12) @(negedge clk);
        reset_button = 0;
    endtask

    task automatic expect_boot;
        expect_text("tang-primer-25k platform ROM\r\nApplication flash offset: 00100000");
        expect_text("\r\nFlash JEDEC ID: 0b4017\r\nFlash quad XIP: PASS\r\nSend U to load\r\n");
        if (~led_n !== 8'h00) $fatal(1, "Unexpected PMOD activity in boot ROM");
    endtask

    task automatic test_isa;
        send_byte("U");
        expect_text("J2 loader\r\n");
        // Read back the packed application magic through the loader.
        fork
            begin
                logic [95:0] request;
                request = {"J2RD", 32'd0, 32'd4};
                for (int i = 0; i < 12; i++) send_byte(request[95 - i*8 -: 8]);
            end
            begin
                expect_text("Read flash\r\nJ2X1Read complete\r\n");
            end
        join
        warm_reset();
        expect_boot();
        expect_text("Booting XIP image\r\nStartup initialization passed\r\n");
        // The remaining app output includes the endian-specific SRAM byte order.
        begin
            string tail_marker = "XIP CPU tests passed\r\n";
            int matched = 0;
            while (matched < tail_marker.len()) begin
                byte received;
                receive_byte(received);
                if (received == tail_marker[matched]) matched++;
                else matched = int'(received == tail_marker[0]);
            end
        end
        warm_reset();
        // Redirect the first instruction fetch to the word just past rank 1.
        do @(negedge dut.pll_clkout0);
        while (dut.controller_io_reset || !dut.soc_platform.cpu_io_ibus_address_HTRANS[1] ||
               !dut.soc_platform.matrix_io_managers_0_HREADY);
        force dut.soc_platform.cpu_io_ibus_address_HADDR = 32'h84000000;
        @(posedge dut.pll_clkout0);
        #1;
        release dut.soc_platform.cpu_io_ibus_address_HADDR;
        if (!dut.soc_platform.matrix_io_managers_0_HRESP || dut.soc_platform.matrix_io_managers_0_HREADY)
            $fatal(1, "Expected first AHB error cycle above SDRAM");
        @(posedge dut.pll_clkout0);
        #1;
        if (!dut.soc_platform.matrix_io_managers_0_HRESP || !dut.soc_platform.matrix_io_managers_0_HREADY)
            $fatal(1, "Expected completing AHB error cycle above SDRAM");
        $display("PASS: UART loader readback, XIP ISA application and address fault");
    endtask

    initial begin
        expect_boot();
        if ($test$plusargs("board_test")) begin
            expect_text("Booting XIP image\r\nVexJ2 SDRAM test\r\n");
            if (~led_n !== 8'h01) $fatal(1, "Missing board-test start on PMOD LEDs");
            if ($test$plusargs("full_sweep")) begin
                expect_text("Full-rank write/read at 80000000\r\n");
                expect_text("Full-rank write/read at 82000000\r\n");
            end
            expect_text("SDRAM passed: 2 x 32 MiB\r\n");
            if (~led_n !== 8'h55) $fatal(1, "Incorrect SDRAM result on PMOD LEDs");
            $display("PASS: standalone XIP board test, both SDRAM ranks and PMOD LEDs");
        end else begin
            test_isa();
        end
        if (!entered_app) $fatal(1, "Missing instruction fetch at application main %08x", app_entry);
        $finish;
    end
    initial begin
        repeat ($test$plusargs("full_sweep") ? 600000 : 4000) #1ms;
        $fatal(1, "Timed out waiting for board UART");
    end
endmodule
