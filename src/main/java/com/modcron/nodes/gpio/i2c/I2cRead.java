// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.gpio.i2c;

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
import com.modcron.nodes.gpio.device.DeviceRefused;
import java.util.ArrayList;
import java.util.List;

/**
 * I2C Read: reads bytes from a device on an I2C bus for each Modcron message, from a register
 * (written first, in the same transfer) or straight.
 */
@NodeType(
    id = "i2c-read",
    name = "I2C Read",
    category = "hardware",
    icon = "download",
    description =
        "Reads bytes from a device on an I2C bus for each Modcron message: a sensor, a clock, an"
            + " expander. With a register the node writes it first and then reads, in one transfer"
            + " (a repeated start, as most devices expect); without one it reads straight. The"
            + " bytes are written into the Modcron message as an array of numbers, as hex text or"
            + " as an attachment, and it goes on by 'out'. At most "
            + Link.MAX_BYTES
            + " bytes in one transfer. Nodes on one bus take turns. When no device answers at"
            + " the address the Modcron message goes to the error output saying so; when the bus"
            + " is not there or the server may not open it, the node raises its alarm and each"
            + " Modcron message tries again. Simulated, it reads nothing: it says what it would"
            + " read and the Modcron message goes on unchanged.")
public class I2cRead implements ProcessNode<I2cRead.Config> {

  public record Config(
      @Field(
              label = "Bus",
              kind = FieldKind.SERVICE,
              serviceType = "i2c-bus",
              required = true,
              help = "The I2C bus service: /dev/i2c-1 on a Raspberry Pi.")
          String bus,
      @Field(label = "Address", required = true, help = Addresses.ADDRESS_HELP) String address,
      @Field(label = "Register", templates = true, help = Addresses.REGISTER_HELP)
          String register,
      @Field(
              label = "Length",
              defaultValue = "1",
              help = "How many bytes to read." + Link.LIMIT_HELP)
          Integer length,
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
              help = "Where in the Modcron message the bytes are written.")
          String resultPath,
      @Field(
              label = "Attachment",
              defaultValue = "\"i2c\"",
              showWhen = "form=" + Bytes.AS_ATTACHMENT,
              help = "The name of the attachment the bytes are written to.")
          String attachment) {}

  private volatile Link link;

  @Override
  public void start(NodeHost<Config> host) throws Exception {
    if (host.simulating()) return; // a simulated node leaves the bus alone
    link = Held.mistake(host, () -> Link.of(host, host.config().bus(), host.config().address()));
    link.held.start(host);
  }

  @Override
  public Outputs onMessage(Message in, NodeHost<Config> host) throws NodeError {
    Config c = host.config();
    int length = c.length() == null ? 1 : c.length();
    byte[] register = Addresses.register(render(c.register(), in));
    Link known = link;
    if (known == null) {
      known = Link.of(host, c.bus(), c.address());
      if (!host.simulating()) link = known;
    }
    Link l = known;
    String reading =
        "read "
            + length
            + (length == 1 ? " byte" : " bytes")
            + " from "
            + l.where()
            + (register.length == 0 ? "" : " at register 0x" + Bytes.hex(register).replace(" ", ""));
    if (host.simulating()) {
      host.log().info("Simulated: would " + reading + "; the bus was left alone.");
      return Outputs.to("out", in);
    }
    byte[] got =
        l.transfer(
            host,
            "read from",
            false,
            device -> {
              byte[] buffer = new byte[length];
              int n;
              if (register.length == 0) n = device.read(buffer, 0, length);
              else if (register.length == 1)
                n = device.readRegister(register[0] & 0xff, buffer, 0, length);
              else n = device.readRegister(register, buffer, 0, length);
              if (n < length) {
                throw new DeviceRefused(
                    "The device at " + l.where() + " gave " + Math.max(n, 0) + " of the "
                        + length + " bytes asked for.");
              }
              return buffer;
            });
    host.log().debug("Did " + reading + ": " + Bytes.shortHex(got));
    String where = Bytes.AS_ATTACHMENT.equals(c.form()) ? c.attachment() : c.resultPath();
    return Outputs.to("out", Bytes.write(in, got, c.form(), where, host.json()));
  }

  @Override
  public void stop(NodeHost<Config> host) {
    Link l = link;
    link = null;
    if (l != null) l.held.letGo(host);
  }

  @Override
  public List<Problem> validate(Config c, DraftView draft) {
    List<Problem> problems = new ArrayList<>();
    String a = Addresses.addressProblem(c.address());
    if (a != null) problems.add(Problem.error("address", a));
    Addresses.checkRegister("register", c.register(), problems);
    int length = c.length() == null ? 1 : c.length();
    if (length < 1 || length > Link.MAX_BYTES) {
      problems.add(
          Problem.error(
              "length", "Read 1 to " + Link.MAX_BYTES + " bytes in one transfer, not " + length + "."));
    }
    if (!Bytes.AS_ATTACHMENT.equals(c.form())) {
      String p = c.resultPath() == null || c.resultPath().isBlank() ? "payload" : c.resultPath();
      if (!Path.isValid(p)) problems.add(Problem.error("resultPath", "Not a path: " + p));
    } else if (c.attachment() == null || c.attachment().isBlank()) {
      problems.add(Problem.error("attachment", "Name the attachment the bytes are written to."));
    }
    return problems;
  }

  /** A template filled in from the Modcron message. */
  static String render(String template, Message in) throws NodeError {
    if (template == null || !template.contains("{{")) return template;
    try {
      return Path.render(template, in);
    } catch (IllegalArgumentException e) {
      throw new NodeError("Could not fill in " + template + ": " + e.getMessage(), e);
    }
  }
}
