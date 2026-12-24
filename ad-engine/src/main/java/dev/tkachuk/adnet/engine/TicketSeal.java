package dev.tkachuk.adnet.engine;

import static java.nio.charset.StandardCharsets.US_ASCII;

import dev.tkachuk.adnet.contracts.Device;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.ShortBufferException;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;

/**
 * Turns a ticket into text for a link and back. The text is signed with HMAC-SHA256: whoever changes the price, the
 * campaign or anything else in it has to know the key. For one thread.
 */
public final class TicketSeal {

    /** How long the text of a ticket is. Its characters need no encoding in a URL. */
    public static final int TEXT_LENGTH = 86;

    public static final int MIN_KEY_BYTES = 32;

    private static final byte VERSION = 1;
    private static final int CONTENT_BYTES = 48;
    private static final int SIGNATURE_BYTES = 16;
    private static final String ALGORITHM = "HmacSHA256";

    private final Mac mac;
    private final byte[] raw = new byte[CONTENT_BYTES + SIGNATURE_BYTES];
    private final ByteBuffer fields = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
    private final byte[] signature = new byte[32];

    public TicketSeal(byte[] key) {
        if (key.length < MIN_KEY_BYTES) {
            throw new IllegalArgumentException(
                    "the key for links needs at least " + MIN_KEY_BYTES + " bytes, not " + key.length);
        }
        try {
            mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(key, ALGORITHM));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("every JDK has " + ALGORITHM, e);
        }
    }

    /** The {@value #TEXT_LENGTH} characters of the ticket. */
    public byte[] seal(AdTicket ticket) {
        fields.put(0, VERSION);
        fields.put(1, (byte) ticket.device().code());
        fields.putShort(2, ticket.country());
        fields.putInt(4, ticket.campaignId());
        fields.putLong(8, ticket.impressionId());
        fields.putLong(16, ticket.priceMicros());
        fields.putLong(24, ticket.userHash());
        fields.putLong(32, ticket.keywordHash());
        fields.putInt(40, ticket.slot());
        fields.putFloat(44, ticket.clickChance());
        sign();
        System.arraycopy(signature, 0, raw, CONTENT_BYTES, SIGNATURE_BYTES);
        return Base64.getUrlEncoder().withoutPadding().encode(raw);
    }

    /** The ticket in this text, or null if the text is not one that was sealed with this key. */
    public @Nullable AdTicket open(String text) {
        if (text.length() != TEXT_LENGTH) {
            return null;
        }
        byte[] decoded;
        try {
            decoded = Base64.getUrlDecoder().decode(text.getBytes(US_ASCII));
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (decoded.length != raw.length) {
            return null;
        }
        System.arraycopy(decoded, 0, raw, 0, raw.length);
        sign();
        // Takes the same time wherever the first difference is, so the signature cannot be guessed byte by byte.
        boolean genuine = MessageDigest.isEqual(
                Arrays.copyOf(signature, SIGNATURE_BYTES), Arrays.copyOfRange(raw, CONTENT_BYTES, raw.length));
        if (!genuine || fields.get(0) != VERSION) {
            return null;
        }
        return new AdTicket(
                fields.getLong(8),
                fields.getInt(4),
                fields.getLong(16),
                fields.getInt(40),
                fields.getLong(24),
                fields.getLong(32),
                fields.getFloat(44),
                fields.getShort(2),
                deviceOf(fields.get(1)));
    }

    private void sign() {
        mac.update(raw, 0, CONTENT_BYTES);
        try {
            mac.doFinal(signature, 0);
        } catch (ShortBufferException e) {
            throw new IllegalStateException("SHA-256 has 32 bytes", e);
        }
    }

    private static Device deviceOf(byte code) {
        for (Device device : Device.values()) {
            if (device.code() == code) {
                return device;
            }
        }
        throw new IllegalStateException("a sealed ticket has the device " + code);
    }
}
