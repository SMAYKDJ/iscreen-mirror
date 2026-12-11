package com.smaykdj.iscreenmirror

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue

/**
 * Contrato de transporte: qualquer forma de enviar os bytes H.264 (Annex-B,
 * já com start codes 00 00 00 01) para o receptor deve implementar isso.
 *
 * Hoje só existe [TcpRawH264Sender], que é um modo de TESTE genérico (TCP cru).
 * Ele NÃO é o protocolo real do aparelho "iScreen" / chip Hi-Chip B200 — serve
 * para validar que a captura de tela + codificação H.264 funcionam, usando
 * `ffplay -f h264 tcp://...?listen` do lado do computador como receptor.
 *
 * Quando o protocolo real for descoberto (via captura de tráfego do app
 * oficial HCCast), implemente uma nova classe aqui, por exemplo:
 *   class HcCastRtpSender(...) : StreamSender
 * e troque a instância usada em [ScreenCaptureService].
 */
interface StreamSender {
    @Throws(IOException::class)
    fun connect()

    fun sendEncodedFrame(data: ByteArray, offset: Int, size: Int, isKeyFrame: Boolean)

    fun close()
}

/**
 * Implementação de teste: abre um socket TCP cliente para host:port e escreve
 * o stream H.264 Annex-B cru, sem nenhum empacotamento. Útil para validar a
 * captura local com `ffplay` antes de implementarmos o protocolo real do
 * aparelho.
 */
class TcpRawH264Sender(private val host: String, private val port: Int) : StreamSender {

    private var socket: Socket? = null
    private val writeQueue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var running = false
    private var writerThread: Thread? = null

    override fun connect() {
        val s = Socket()
        s.connect(InetSocketAddress(host, port), 5000)
        socket = s
        running = true
        writerThread = Thread {
            val out = s.getOutputStream()
            try {
                while (running) {
                    val chunk = writeQueue.take()
                    if (chunk.isEmpty()) break
                    out.write(chunk)
                    out.flush()
                }
            } catch (_: InterruptedException) {
            } catch (_: IOException) {
            }
        }.also { it.start() }
    }

    override fun sendEncodedFrame(data: ByteArray, offset: Int, size: Int, isKeyFrame: Boolean) {
        if (!running) return
        val copy = ByteArray(size)
        System.arraycopy(data, offset, copy, 0, size)
        writeQueue.offer(copy)
    }

    override fun close() {
        running = false
        writeQueue.offer(ByteArray(0))
        try {
            writerThread?.join(1000)
        } catch (_: InterruptedException) {
        }
        try {
            socket?.close()
        } catch (_: IOException) {
        }
        socket = null
    }
}
