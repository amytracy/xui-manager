package dev.autorasqr.xuimanager.domain.model

/** The suffix identifies the client preset after panel reloads and backups. */
enum class SelfStealProfile(val suffix: String, val transport: InboundTransport) {
    VISION("", InboundTransport.TCP),
    RAW_MUX("-raw-mux", InboundTransport.TCP),
    RAW_MUX_KEEP("-raw-mux-keep", InboundTransport.TCP),
    XHTTP("-xhttp", InboundTransport.XHTTP),
    XHTTP_FRAGMENT("-xhttp-frag", InboundTransport.XHTTP),
    XHTTP_XMUX_2("-xhttp-xmux2", InboundTransport.XHTTP),
    XHTTP_XMUX_1("-xhttp-xmux1", InboundTransport.XHTTP),
}
