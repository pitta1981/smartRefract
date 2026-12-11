/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */
package org.myorg.myapi;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;

/**
 * Lettore SEG2 (SEG-2 revision 1) basato su NIO.
 *
 * Layout (specifica SEG-2):
 * <pre>
 * File descriptor block
 *   +0  2  ID 0x3A55 (little endian) / 0x553A (big endian)
 *   +2  2  revisione
 *   +4  2  dimensione M del blocco dei puntatori
 *   +6  2  numero di tracce N
 *   +32 M  puntatori alle tracce (4 byte ciascuno)
 *   +32+M  stringhe del file ("CHIAVE valore"), ognuna preceduta da 2 byte di lunghezza
 * Trace descriptor block (a ogni puntatore)
 *   +0  2  ID 0x4422
 *   +2  2  dimensione del blocco header (32 fissi + stringhe)
 *   +4  4  dimensione del blocco dati in byte
 *   +8  4  numero di campioni
 *   +12 1  formato dati
 *   +32    stringhe del trace
 * </pre>
 * Le stringhe del file valgono per tutte le tracce, quelle del trace le sovrascrivono:
 * SOURCE_LOCATION / RECEIVER_LOCATION possono quindi stare in entrambi i blocchi.
 */
public class NIOInputFile {

    private static final int FILE_ID_LE = 0x3A55;
    private static final int FILE_ID_BE = 0x553A;
    private static final int TRACE_ID = 0x4422;
    private static final int FIXED_BLOCK = 32;

    public RandomAccessFile fileInput;
    public FileChannel fCH = null;
    public int type;
    public File f;
    public int number;
    public long pointer[];

    private ByteOrder order = ByteOrder.LITTLE_ENDIAN;
    private long fileSize;
    private List<String> fileStrings = new ArrayList<String>();

    public NIOInputFile(File file) throws java.util.zip.DataFormatException, FileNotFoundException {
        f = file;
        fileInput = new RandomAccessFile(file, "r");
        fCH = fileInput.getChannel();
        try {
            fileSize = fCH.size();
            ByteBuffer head = readAt(0, FIXED_BLOCK);
            if (head == null || head.remaining() < FIXED_BLOCK) {
                throw new java.util.zip.DataFormatException("File SEG2 troncato");
            }

            // l'ID del file indica anche l'endianness di tutto il file
            int idLE = ((head.get(1) & 0xFF) << 8) | (head.get(0) & 0xFF);
            if (idLE == FILE_ID_LE) {
                order = ByteOrder.LITTLE_ENDIAN;
            } else if (idLE == FILE_ID_BE) {
                order = ByteOrder.BIG_ENDIAN;
            } else {
                throw new java.util.zip.DataFormatException("ID SEG2 non valido: 0x" + Integer.toHexString(idLE));
            }
            head.order(order);

            int pointerBlock = head.getShort(4) & 0xFFFF;
            int declared = head.getShort(6) & 0xFFFF;
            // il blocco puntatori puo' contenere meno puntatori di quelli dichiarati
            number = (pointerBlock >= 4) ? Math.min(declared, pointerBlock / 4) : declared;

            ByteBuffer pb = readAt(FIXED_BLOCK, number * 4);
            pointer = new long[number];
            if (pb == null) {
                number = 0;
                pointer = new long[0];
            } else {
                pb.order(order);
                int avail = pb.remaining() / 4;
                if (avail < number) {
                    System.err.println("SEG2 " + file.getName() + ": puntatori troncati (" + avail + "/" + number + ")");
                    number = avail;
                    pointer = new long[number];
                }
                for (int i = 0; i < number; i++) {
                    pointer[i] = pb.getInt() & 0xFFFFFFFFL;
                }
            }

            // stringhe del file, ereditate da ogni traccia
            long strStart = FIXED_BLOCK + (long) pointerBlock;
            long strEnd = (number > 0) ? pointer[0] : fileSize;
            if (strEnd > strStart && strEnd <= fileSize) {
                ByteBuffer sb = readAt(strStart, (int) (strEnd - strStart));
                if (sb != null) {
                    fileStrings = parseStrings(sb);
                }
            }
        } catch (java.util.zip.DataFormatException e) {
            close();
            throw e;
        } catch (IOException e) {
            System.err.println("IO error: " + e);
            number = 0;
            pointer = new long[0];
        }
        System.out.println("NIOInputFile: " + file.getName() + " - " + number + " tracce, "
                + (order == ByteOrder.LITTLE_ENDIAN ? "little" : "big") + " endian");
    }

    public int byte2UnsignedInt(byte b) {
        return b & 0xFF;
    }

    /** Legge len byte a partire da pos (anche con letture parziali). Ritorna null se pos e' oltre la fine. */
    private ByteBuffer readAt(long pos, int len) throws IOException {
        if (len < 0 || pos < 0 || pos > fileSize) {
            return null;
        }
        int want = (int) Math.min(len, fileSize - pos);
        ByteBuffer bb = ByteBuffer.allocate(want);
        while (bb.hasRemaining()) {
            int n = fCH.read(bb, pos + bb.position());
            if (n < 0) {
                break;
            }
        }
        bb.flip();
        return bb;
    }

    /**
     * Separa un blocco di stringhe SEG2: ognuna e' preceduta da 2 byte con la propria
     * lunghezza (prefisso incluso) e termina con NUL. Una lunghezza < 2 chiude il blocco.
     */
    private List<String> parseStrings(ByteBuffer b) {
        List<String> out = new ArrayList<String>();
        int pos = 0;
        int end = b.limit();
        while (pos + 2 <= end) {
            int len = (order == ByteOrder.LITTLE_ENDIAN)
                    ? ((b.get(pos + 1) & 0xFF) << 8) | (b.get(pos) & 0xFF)
                    : ((b.get(pos) & 0xFF) << 8) | (b.get(pos + 1) & 0xFF);
            if (len < 2 || pos + len > end) {
                break;
            }
            int textLen = len - 2;
            StringBuilder sb = new StringBuilder(textLen);
            for (int i = 0; i < textLen; i++) {
                char c = (char) (b.get(pos + 2 + i) & 0xFF);
                if (c == 0) {
                    break;
                }
                sb.append(c);
            }
            out.add(sb.toString());
            pos += len;
        }
        return out;
    }

    Trace getTrace(int traceNum) {
        Trace p = new Trace(0);
        try {
            long beginPos = pointer[traceNum];
            ByteBuffer h = readAt(beginPos, FIXED_BLOCK);
            if (h == null || h.remaining() < FIXED_BLOCK) {
                System.err.println("Trace " + traceNum + ": header oltre la fine del file (0x" + Long.toHexString(beginPos) + ")");
                return p;
            }
            h.order(order);

            int id = h.getShort(0) & 0xFFFF;
            if (id != TRACE_ID) {
                System.err.println("Trace " + traceNum + ": ID non valido 0x" + Integer.toHexString(id)
                        + " a 0x" + Long.toHexString(beginPos));
                return p;
            }
            int sizeHeader = h.getShort(2) & 0xFFFF;
            long sizeData = h.getInt(4) & 0xFFFFFFFFL;
            long numSamplesL = h.getInt(8) & 0xFFFFFFFFL;
            type = h.get(12) & 0xFF;

            // numero di campioni e dimensione del dato devono stare nel file
            long dataStart = beginPos + sizeHeader;
            long maxData = Math.max(0, fileSize - dataStart);
            if (sizeData > maxData) {
                System.err.println("Trace " + traceNum + ": dati troncati (" + sizeData + " > " + maxData + ")");
                sizeData = maxData;
            }
            int bytesPerSample = bytesPerSample(type, numSamplesL, sizeData);
            long numSamplesMax = sizeData / bytesPerSample;
            int numSamples = (int) Math.min(numSamplesL, numSamplesMax);

            p = new Trace(numSamples);
            p.setNum(traceNum);

            // header: stringhe del file (ereditate) e poi quelle del trace (prevalgono)
            List<String> strings = new ArrayList<String>(fileStrings);
            if (sizeHeader > FIXED_BLOCK) {
                ByteBuffer tb = readAt(beginPos + FIXED_BLOCK, sizeHeader - FIXED_BLOCK);
                if (tb != null) {
                    strings.addAll(parseStrings(tb));
                }
            }
            p.setHeaderStrings(strings);

            ByteBuffer dataBuf = readAt(dataStart, (int) sizeData);
            if (dataBuf == null) {
                return p;
            }
            dataBuf.order(order);

            double somma = 0.0;
            double sommaabs = 0.0;
            for (int i = 0; i < numSamples; i++) {
                double val;
                switch (type) {
                    case 4: // 32-bit float
                        val = dataBuf.getFloat();
                        break;
                    case 5: // 64-bit float
                        val = dataBuf.getDouble();
                        break;
                    case 1: // 16-bit fixed point
                    case 10:
                        val = dataBuf.getShort();
                        break;
                    case 2: // 32-bit fixed point
                        val = dataBuf.getInt();
                        break;
                    default:
                        if (bytesPerSample == 2) {
                            val = dataBuf.getShort();
                        } else if (bytesPerSample == 4) {
                            val = dataBuf.getInt();
                        } else if (bytesPerSample == 8) {
                            val = dataBuf.getDouble();
                        } else {
                            val = dataBuf.get();
                        }
                        break;
                }

                somma += val;
                sommaabs += Math.abs(val);
                if (val > p.getMaxValue()) {
                    p.setMaxValue(val);
                }
                p.set(i, val);
            }

            p.setmedia(somma, numSamples);
            p.setMediaAbs(sommaabs, numSamples);

        } catch (java.nio.BufferUnderflowException bue) {
            System.err.println("BufferUnderflowException in trace " + traceNum + ": " + bue);
            bue.printStackTrace();
        } catch (Exception e) {
            System.err.println("Exception in trace " + traceNum + ": " + e);
            e.printStackTrace();
        }
        return p;
    }

    /** Byte per campione dal codice formato SEG2; per formati ignoti si deduce dal blocco dati. */
    private static int bytesPerSample(int fmt, long numSamples, long sizeData) {
        switch (fmt) {
            case 1:
            case 10:
                return 2;
            case 2:
            case 4:
                return 4;
            case 5:
                return 8;
            default:
                if (numSamples > 0 && sizeData / numSamples > 0) {
                    return (int) (sizeData / numSamples);
                }
                return 2;
        }
    }

    public TraceSet getTraceSet() {
        TraceSet s = new TraceSet(number);
        for (int i = 0; i < number; i++) {
            s.setTrace(i, getTrace(i));
        }
        return s;
    }

    public void close() {
        // Chiusure indipendenti: se fCH è null (costruttore fallito) il file
        // sottostante deve comunque essere rilasciato.
        try {
            if (fCH != null) {
                fCH.close();
            }
        } catch (Exception e) {
            System.err.println(e);
        }
        try {
            if (fileInput != null) {
                fileInput.close();
            }
        } catch (Exception e) {
            System.err.println(e);
        }
    }
}
