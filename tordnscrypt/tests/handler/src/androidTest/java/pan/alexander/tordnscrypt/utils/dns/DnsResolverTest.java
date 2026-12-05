package pan.alexander.tordnscrypt.utils.dns;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Uses parsed DNS packets without opening sockets or making external requests. */
@RunWith(AndroidJUnit4.class)
public class DnsResolverTest {
    private static final class ResponseResolver extends DnsResolver {
        private final int responseCode;
        private final int answerType;
        private final byte[] answer;

        ResponseResolver(int type, int responseCode, int answerType, byte[] answer) {
            super("192.0.2.53", type, 1);
            this.responseCode = responseCode;
            this.answerType = answerType;
            this.answer = answer;
        }

        @Override DnsResponse request(String server, String host, int recordType) throws IOException {
            if (responseCode < 0) return null;
            DnsRequest request = new DnsRequest((short) 123, recordType, host);
            byte[] question = request.toDnsQuestionData();
            question[2] = (byte) 0x81;
            question[3] = (byte) (0x80 | responseCode);
            question[7] = (byte) (answer == null ? 0 : 1);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream data = new DataOutputStream(bytes)) {
                data.write(question);
                if (answer != null) {
                    data.writeShort(0xc00c);
                    data.writeShort(answerType);
                    data.writeShort(1);
                    data.writeInt(60);
                    data.writeShort(answer.length);
                    data.write(answer);
                }
            }
            return new DnsResponse(server, Record.Source.Udp, request, bytes.toByteArray());
        }
    }

    private static Record[] lookup(int type, int code, int answerType, byte[] answer) throws IOException {
        ResponseResolver resolver = new ResponseResolver(type, code, answerType, answer);
        return type == Record.TYPE_PTR
                ? resolver.reverseResolve("192.0.2.1")
                : resolver.resolve(new Domain("example.com"));
    }

    @Test public void errorResponsesThrowForAddressAndReverseLookups() {
        for (int type : new int[]{Record.TYPE_A, Record.TYPE_AAAA, Record.TYPE_PTR}) {
            for (int code = 1; code <= 15; code++) {
                if (code == 3) continue;
                final int responseCode = code;
                IOException error = assertThrows(IOException.class,
                        () -> lookup(type, responseCode, type, null));
                assertTrue(error.getMessage().contains(Integer.toString(code)));
            }
        }
    }

    @Test public void serverFailureDoesNotAcceptIncludedAnswers() {
        assertThrows(IOException.class,
                () -> lookup(Record.TYPE_A, 2, Record.TYPE_A, new byte[]{(byte) 192, 0, 2, 1}));
    }

    @Test public void noDataRemainsAnEmptyResult() throws IOException {
        for (int type : new int[]{Record.TYPE_A, Record.TYPE_AAAA, Record.TYPE_PTR}) {
            assertNull(lookup(type, 0, type, null));
        }
    }

    @Test public void nonexistentNameRemainsAnEmptyResult() throws IOException {
        for (int type : new int[]{Record.TYPE_A, Record.TYPE_AAAA, Record.TYPE_PTR}) {
            assertNull(lookup(type, 3, type, null));
        }
    }

    @Test public void nonexistentCnameTargetRemainsAnEmptyResult() throws IOException {
        for (int type : new int[]{Record.TYPE_A, Record.TYPE_AAAA, Record.TYPE_PTR}) {
            assertNull(lookup(type, 3, Record.TYPE_CNAME,
                    new byte[]{6, 't', 'a', 'r', 'g', 'e', 't', 0}));
        }
    }

    @Test public void successfulIpv4AnswerIsRetained() throws IOException {
        Record[] records = lookup(Record.TYPE_A, 0, Record.TYPE_A, new byte[]{(byte) 192, 0, 2, 1});
        assertEquals(1, records.length);
        assertEquals("192.0.2.1", records[0].value);
    }

    @Test public void successfulIpv6AnswerIsRetained() throws IOException {
        byte[] address = new byte[16];
        address[0] = 0x20;
        address[1] = 0x01;
        address[2] = 0x0d;
        address[3] = (byte) 0xb8;
        address[15] = 1;
        Record[] records = lookup(Record.TYPE_AAAA, 0, Record.TYPE_AAAA, address);
        assertEquals(1, records.length);
        assertEquals(Record.TYPE_AAAA, records[0].type);
        assertTrue(records[0].value.endsWith(":1"));
    }

    @Test public void successfulReverseAnswerIsRetained() throws IOException {
        Record[] records = lookup(Record.TYPE_PTR, 0, Record.TYPE_PTR,
                new byte[]{6, 't', 'a', 'r', 'g', 'e', 't', 0});
        assertEquals(1, records.length);
        assertEquals("target", records[0].value);
    }

    @Test public void missingResponseStillThrows() {
        for (int type : new int[]{Record.TYPE_A, Record.TYPE_PTR}) {
            assertThrows(IOException.class, () -> lookup(type, -1, type, null));
        }
    }
}
