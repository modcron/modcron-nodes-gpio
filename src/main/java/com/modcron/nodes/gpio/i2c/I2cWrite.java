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
import java.util.ArrayList;
import java.util.List;

/** I2C Write: writes bytes to a device on an I2C bus for each Modcron message. */
@NodeType(
    id = "i2c-write",
    name = "I2C Write",
    category = "hardware",
    icon = "upload",
    description =
        "Writes bytes to a device on an I2C bus for each Modcron message: a setting, a display's"
            + " data, an expander's outputs. The bytes come from the Modcron message (an array of"
            + " numbers 0 to 255 or hex text), from one of its attachments, or are fixed in the"
            + " node; with a register, the register goes first, in the same transfer. At most "
            + Link.MAX_BYTES
            + " bytes in one transfer. The Modcron message goes on by 'out' unchanged. Nodes on"
            + " one bus take turns. When no device answers at the address, or the bytes are not"
            + " bytes, the Modcron message goes to the error output saying so; when the bus is not"
            + " there or the server may not open it, the node raises its alarm and each Modcron"
            + " message tries again. Not safe to simulate: simulated, it writes nothing and says"
            + " what it would write.")
public class I2cWrite implements ProcessNode<I2cWrite.Config> {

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
              label = "Bytes from",
              kind = FieldKind.SELECT,
              options = {Bytes.FROM_MESSAGE, Bytes.FROM_ATTACHMENT, Bytes.FIXED},
              defaultValue = "\"" + Bytes.FROM_MESSAGE + "\"",
              help = Bytes.SOURCE_HELP + Link.LIMIT_HELP)
          String source,
      @Field(
              label = "Data path",
              kind = FieldKind.PATH,
              defaultValue = "\"payload\"",
              showWhen = "source=" + Bytes.FROM_MESSAGE,
              help = "Where in the Modcron message the bytes are.")
          String dataPath,
      @Field(
              label = "Attachment",
              defaultValue = "\"i2c\"",
              showWhen = "source=" + Bytes.FROM_ATTACHMENT,
              help = "The name of the attachment whose bytes are written.")
          String attachment,
      @Field(
              label = "Bytes",
              showWhen = "source=" + Bytes.FIXED,
              help = "The bytes to write, in hex: \"01 ff\".")
          String bytes) {}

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
    byte[] register = Addresses.register(I2cRead.render(c.register(), in));
    byte[] data =
        Bytes.toSend(
            in, c.source(), where(c), Link.MAX_BYTES - register.length, "I2C transfer");
    Link l = link;
    if (l == null) {
      l = Link.of(host, c.bus(), c.address());
      if (!host.simulating()) link = l;
    }
    String writing =
        "write "
            + (data.length == 0 ? "nothing" : Bytes.shortHex(data))
            + " to "
            + l.where()
            + (register.length == 0 ? "" : " at register 0x" + Bytes.hex(register).replace(" ", ""));
    if (host.simulating()) {
      host.log().info("Simulated: would " + writing + "; the bus was left alone.");
      return Outputs.to("out", in);
    }
    if (data.length == 0 && register.length == 0) {
      throw new NodeError("Nothing to write to " + l.where() + ": no register and no bytes.");
    }
    l.transfer(
        host,
        "write to",
        true,
        device -> {
          if (register.length == 0) device.write(data, 0, data.length);
          else if (register.length == 1)
            device.writeRegister(register[0] & 0xff, data, 0, data.length);
          else device.writeRegister(register, data, 0, data.length);
          return null;
        });
    host.log().debug("Did " + writing + ".");
    return Outputs.to("out", in);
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
    String source = c.source() == null ? Bytes.FROM_MESSAGE : c.source();
    switch (source) {
      case Bytes.FIXED -> {
        try {
          byte[] b = Bytes.hex(c.bytes() == null ? "" : c.bytes(), "the fixed bytes");
          if (b.length > Link.MAX_BYTES) {
            problems.add(
                Problem.error("bytes", "At most " + Link.MAX_BYTES + " bytes in one transfer."));
          }
        } catch (NodeError e) {
          problems.add(Problem.error("bytes", e.getMessage()));
        }
      }
      case Bytes.FROM_ATTACHMENT -> {
        if (c.attachment() == null || c.attachment().isBlank()) {
          problems.add(Problem.error("attachment", "Name the attachment whose bytes are written."));
        }
      }
      default -> {
        String p = c.dataPath() == null || c.dataPath().isBlank() ? "payload" : c.dataPath();
        if (!Path.isValid(p)) problems.add(Problem.error("dataPath", "Not a path: " + p));
      }
    }
    return problems;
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
