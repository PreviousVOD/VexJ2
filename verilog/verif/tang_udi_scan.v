`timescale 1ns/1ps

module tang_udi_scan;
  reg clk = 0;
  reg rst_n = 0;
  reg tck = 0;
  reg tms = 1;
  reg tdi = 0;
  reg trst_n = 0;
  wire tdo;
  tri1 i2c_scl, i2c_sda;
  reg [31:0] scanned;
  reg [31:0] expected;
  integer bit_index;

  j2_tang_primer_udi dut (
    .clk24(clk), .rst_n(rst_n), .uart_rx(1'b1),
    .i2c_scl(i2c_scl), .i2c_sda(i2c_sda),
    .uart_tx(), .rgb_led(), .spi_clk(), .spi_cs(), .spi_data(), .spi_data_enable(),
    .udi_tck(tck), .udi_tms(tms), .udi_tdi(tdi), .udi_trst_n(trst_n), .udi_tdo(tdo)
  );
  always #16 clk = ~clk;

  task tick;
    input next_tms;
    begin
      tms = next_tms;
      #250 tck = 1;
      #500 tck = 0;
      #250;
    end
  endtask

  initial begin
    if (!$value$plusargs("idcode=%h", expected)) begin
      $display("Expected UDI IDCODE must be provided");
      $stop;
    end
    repeat (4) @(negedge clk);
    rst_n = 1;
    repeat (300) @(negedge clk);
    trst_n = 1;
    repeat (6) tick(1); // Test-Logic-Reset selects IDCODE
    tick(0); // Run-Test/Idle
    tick(1); // Select-DR-Scan
    tick(0); // Capture-DR
    tick(0); // Shift-DR
    for (bit_index = 0; bit_index < 32; bit_index = bit_index + 1) begin
      scanned[bit_index] = tdo;
      tick(bit_index == 31);
    end
    if (scanned !== expected) begin
      $display("UDI IDCODE %08h, expected %08h", scanned, expected);
      $stop;
    end

    tick(1); // Update-DR
    tick(1); // Select-DR-Scan
    tick(1); // Select-IR-Scan
    tick(0); // Capture-IR
    tick(0); // Shift-IR
    tdi = 1;
    repeat (15) tick(0);
    tick(1); // Exit1-IR after shifting the 16th one
    tick(1); // Update-IR selects BYPASS
    tick(1); // Select-DR-Scan
    tick(0); // Capture-DR
    tick(0); // Shift-DR
    for (bit_index = 0; bit_index < 4; bit_index = bit_index + 1) begin
      tdi = bit_index[0];
      tick(0);
      if (tdo !== tdi) begin
        $display("UDI BYPASS returned %b for TDI %b", tdo, tdi);
        $stop;
      end
    end
    trst_n = 0;
    repeat (16) @(negedge clk);
    if (tdo !== 1'b0) begin
      $display("UDI nTRST failed to clear TDO while TCK was idle");
      $stop;
    end
    $display("Tang Primer UDI IDCODE %08h, BYPASS and nTRST passed", scanned);
    $finish;
  end
endmodule
