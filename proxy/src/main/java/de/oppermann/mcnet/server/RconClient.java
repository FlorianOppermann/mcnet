package de.oppermann.mcnet.server;

import de.oppermann.mcnet.common.I18n;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Minimaler RCON-Client (Source-RCON-Protokoll, wie Minecraft es nutzt). */
public final class RconClient {

  private static final int TYPE_RESPONSE = 0;
  private static final int TYPE_COMMAND = 2;
  private static final int TYPE_LOGIN = 3;

  private RconClient() {
  }

  /** Meldet sich an und führt die Befehle nacheinander aus; liefert die Antworten. */
  public static List<String> run(String host, int port, String password, List<String> commands)
      throws IOException {
    try (Socket socket = new Socket()) {
      socket.connect(new InetSocketAddress(host, port), 5000);
      socket.setSoTimeout(10_000);
      OutputStream out = socket.getOutputStream();
      InputStream in = socket.getInputStream();

      write(out, 1, TYPE_LOGIN, password);
      Packet auth = read(in);
      if (auth.type == TYPE_RESPONSE) { // manche Server schicken vorher ein leeres Paket
        auth = read(in);
      }
      if (auth.id == -1) {
        throw new IOException(I18n.tr("rconclient.rcon_anmeldung_abgelehnt_falsches_passwort"));
      }
      List<String> responses = new ArrayList<>();
      int id = 2;
      for (String cmd : commands) {
        write(out, id, TYPE_COMMAND, cmd);
        responses.add(read(in).body);
        id++;
      }
      return responses;
    }
  }

  public record Packet(int id, int type, String body) {
  }

  public static byte[] encode(int id, int type, String body) {
    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
    ByteBuffer b = ByteBuffer.allocate(4 + 4 + 4 + payload.length + 2).order(ByteOrder.LITTLE_ENDIAN);
    b.putInt(4 + 4 + payload.length + 2);
    b.putInt(id);
    b.putInt(type);
    b.put(payload);
    b.put((byte) 0);
    b.put((byte) 0);
    return b.array();
  }

  private static void write(OutputStream out, int id, int type, String body) throws IOException {
    out.write(encode(id, type, body));
    out.flush();
  }

  public static Packet read(InputStream in) throws IOException {
    byte[] lenBytes = in.readNBytes(4);
    if (lenBytes.length < 4) {
      throw new EOFException(I18n.tr("rconclient.rcon_verbindung_geschlossen"));
    }
    int len = ByteBuffer.wrap(lenBytes).order(ByteOrder.LITTLE_ENDIAN).getInt();
    if (len < 10 || len > 1 << 20) {
      throw new IOException(I18n.tr("rconclient.ungueltiges_rcon_paket_laenge", "len", len));
    }
    byte[] data = in.readNBytes(len);
    if (data.length < len) {
      throw new EOFException(I18n.tr("rconclient.rcon_paket_unvollstaendig"));
    }
    ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    int id = b.getInt();
    int type = b.getInt();
    String body = new String(data, 8, len - 10, StandardCharsets.UTF_8);
    return new Packet(id, type, body);
  }
}
