// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.spi;

import com.modcron.node.DraftView;
import com.modcron.node.Field;
import com.modcron.node.FieldKind;
import com.modcron.node.Message;
import com.modcron.node.NodeError;
import com.modcron.node.NodeHost;
import com.modcron.node.NodeType;
import com.modcron.node.Outputs;
import com.modcron.node.Path;
import com.modcron.node.Problem;
import com.modcron.node.ProcessNode;
import com.modcron.nodes.gpio.bus.Bytes;
import com.modcron.nodes.gpio.bus.Held;
import com.pi4j.io.spi.Spi;
import com.pi4j.io.spi.SpiConfig;
import java.util.ArrayList;
import java.util.List;

/**
 * SPI Transfer: sends bytes to an SPI device and returns the bytes that came back meanwhile, for
 * each Modcron message.
 */
@NodeType(
    id = "spi-transfer",
    name = "SPI Transfer",
    category = "hardware",
    icon = "arrows-exchange",
    description =
        "Makes one SPI transfer for each Modcron message: sends bytes to the device and writes the"
            + " bytes that came back meanwhile (as many as were sent) into the Modcron message, as"
            + " an array of numbers, as hex text or as an attachment; it goes on by 'out'. The"
            + " bytes to send come from the Modcron message (an array of numbers 0 to 255 or hex"
            + " text), from one of its attachments, or are fixed in the node (to read a device"
            + " that only answers, send as many 00 bytes as it answers). At most "
            + SpiTransfer.MAX_BYTES
            + " bytes in one transfer. Nodes on one SPI device take turns. When the bytes are not"
            + " bytes the Modcron message goes to the error output saying so; when the device is"
            + " not there or the server may not open it, the node raises its alarm and each"
            + " Modcron message tries again. Not safe to simulate: simulated, it sends nothing and"
            + " says what it would send.")
public class SpiTransfer implements ProcessNode<SpiTransfer.Config> {

  /** The most bytes in one transfer: the Linux SPI driver's own buffer, unless set otherwise. */
  static final int MAX_BYTES = 4096;

  public record Config(
      @Field(
              label = "SPI device",
              kind = FieldKind.SERVICE,
              serviceType = "spi-device",
              required = true,
              help = "The SPI device service: bus, chip select, mode and speed.")
          String device,
      @Field(
              label = "Bytes from",
              kind = FieldKind.SELECT,
              options = {Bytes.FROM_MESSAGE, Bytes.FROM_ATTACHMENT, Bytes.FIXED},
              defaultValue = "\"" + Bytes.FROM_MESSAGE + "\"",
              help =
                  Bytes.SOURCE_HELP
                      + " At most "
                      + MAX_BYTES
                      + " bytes in one transfer (the Linux SPI driver's buffer).")
          String source,
      @Field(
              label = "Data path",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              showWhen = "source=" + Bytes.FROM_MESSAGE,
              help = "Where in the Modcron message the bytes to send are.")
          String dataPath,
      @Field(
              label = "Attachment",
              defaultValue = "\"spi\"",
              showWhen = "source=" + Bytes.FROM_ATTACHMENT,
              help = "The name of the attachment whose bytes are sent.")
          String attachment,
      @Field(
              label = "Bytes",
              showWhen = "source=" + Bytes.FIXED,
              help = "The bytes to send, in hex: \"9f 00 00 00\".")
          String bytes,
      @Field(
              label = "Write as",
              kind = FieldKind.SELECT,
              options = {Bytes.AS_ARRAY, Bytes.AS_HEX, Bytes.AS_ATTACHMENT},
              defaultValue = "\"" + Bytes.AS_ARRAY + "\"",
              help = Bytes.FORM_HELP)
          String form,
      @Field(
              label = "Result path",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              showWhen = "form!=" + Bytes.AS_ATTACHMENT,
              help = "Where in the Modcron message the bytes that came back are written.")
          String resultPath,
      @Field(
              label = "Result attachment",
              defaultValue = "\"spi\"",
              showWhen = "form=" + Bytes.AS_ATTACHMENT,
              help = "The name of the attachment the bytes that came back are written to.")
          String resultAttachment) {}

  private volatile Held<Spi> held;

  @Override
  public void start(NodeHost<Config> host) throws Exception {
    if (host.simulating()) return; // a simulated node leaves the device alone
    Held.mistake(host, () -> held(host)).start(host);
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    byte[] out = Bytes.toSend(in, c.source(), where(c), MAX_BYTES, "SPI transfer");
    if (out.length == 0) throw new NodeError("Nothing to send: an SPI transfer takes 1 byte or more.");
    if (host.simulating()) {
      SpiDevice d = SpiDevice.of(host, c.device());
      host.log()
          .info(
              "Simulated: would send "
                  + Bytes.shortHex(out)
                  + " to "
                  + d.path()
                  + " (mode "
                  + d.modeNumber()
                  + ", "
                  + d.hertz()
                  + " Hz); the device was left alone.");
      return Outputs.to("out", in);
    }
    Held<Spi> h = held(host);
    byte[] back = new byte[out.length];
    try (Held.Use<Spi> use = h.use(host, "SPI device")) {
      try {
        use.io().transfer(out, 0, back, 0, out.length);
      } catch (RuntimeException e) {
        throw h.failed(host, use.io(), e, "transfer with", true);
      }
    }
    host.log().debug("Sent " + Bytes.shortHex(out) + ", got " + Bytes.shortHex(back) + ".");
    String w = Bytes.AS_ATTACHMENT.equals(c.form()) ? c.resultAttachment() : c.resultPath();
    return Outputs.to("out", Bytes.write(in, back, c.form(), w, host.json()));
  }

  @Override
  public void stop(NodeHost<Config> host) {
    Held<Spi> h = held;
    held = null;
    if (h != null) h.letGo(host);
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    String source = c.source() == null ? Bytes.FROM_MESSAGE : c.source();
    switch (source) {
      case Bytes.FIXED -> {
        try {
          byte[] b = Bytes.hex(c.bytes() == null ? "" : c.bytes(), "the fixed bytes");
          if (b.length == 0) problems.add(Problem.error("bytes", "Give 1 byte or more to send."));
          if (b.length > MAX_BYTES) {
            problems.add(Problem.error("bytes", "At most " + MAX_BYTES + " bytes in one transfer."));
          }
        } catch (NodeError e) {
          problems.add(Problem.error("bytes", e.getMessage()));
        }
      }
      case Bytes.FROM_ATTACHMENT -> {
        if (c.attachment() == null || c.attachment().isBlank()) {
          problems.add(Problem.error("attachment", "Name the attachment whose bytes are sent."));
        }
      }
      default -> {
        String p = c.dataPath() == null || c.dataPath().isBlank() ? "payload" : c.dataPath();
        if (!Path.isValid(p)) problems.add(Problem.error("dataPath", "Not a path: " + p));
      }
    }
    if (!Bytes.AS_ATTACHMENT.equals(c.form())) {
      String p = c.resultPath() == null || c.resultPath().isBlank() ? "payload" : c.resultPath();
      if (!Path.isValid(p)) problems.add(Problem.error("resultPath", "Not a path: " + p));
    } else if (c.resultAttachment() == null || c.resultAttachment().isBlank()) {
      problems.add(
          Problem.error("resultAttachment", "Name the attachment the bytes are written to."));
    }
    return problems;
  }

  private Held<Spi> held(NodeHost<Config> host) throws NodeError {
    Held<Spi> h = held;
    if (h != null) return h;
    SpiDevice d = SpiDevice.of(host, host.config().device());
    h =
        new Held<>(
            d.device(),
            "spi", // nodes on one SPI device share it, taking turns
            "the SPI device",
            "mode " + d.modeNumber() + " at " + d.hertz() + " Hz",
            "Not reaching " + d.path(),
            claim ->
                claim
                    .context()
                    .spi()
                    .create(
                        SpiConfig.newBuilder(claim.context())
                            .id(claim.ioId())
                            .bus(d.busNumber())
                            .channel(d.chipSelectNumber())
                            .mode(d.modeNumber())
                            .baud(d.hertz())
                            .build()));
    held = h;
    return h;
  }

  private static String where(Config c) {
    String source = c.source() == null ? Bytes.FROM_MESSAGE : c.source();
    return switch (source) {
      case Bytes.FIXED -> c.bytes();
      case Bytes.FROM_ATTACHMENT -> c.attachment();
      default -> c.dataPath();
    };
  }
}
