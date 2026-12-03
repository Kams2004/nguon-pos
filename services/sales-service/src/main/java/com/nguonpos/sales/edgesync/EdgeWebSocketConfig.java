package com.nguonpos.sales.edgesync;

import com.nguonpos.sales.device.EdgeDeviceAuth;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

import java.util.Map;

/** /edge/v1/ws — accepted only for an enrolled, active till presenting its certificate. */
@Configuration
@EnableWebSocket
public class EdgeWebSocketConfig implements WebSocketConfigurer {

    private final EdgeSyncHandler handler;
    private final EdgeDeviceAuth auth;

    public EdgeWebSocketConfig(EdgeSyncHandler handler, EdgeDeviceAuth auth) {
        this.handler = handler;
        this.auth = auth;
    }

    /** Largest message a till may send (and central accept): a PUSH of everything it sold while offline. */
    static final int MAX_MESSAGE_BYTES = 4 * 1024 * 1024;

    /**
     * The server's default is 8 KB per message: a till back from a day
     * offline sends far more in one PUSH, was cut off (1009 "too big"),
     * reconnected and sent the same batch again — stuck "hors ligne" with its
     * sales waiting. Same ceiling as what central sends a till.
     */
    @Bean
    public ServletServerContainerFactoryBean webSocketContainer() {
        ServletServerContainerFactoryBean c = new ServletServerContainerFactoryBean();
        c.setMaxTextMessageBufferSize(MAX_MESSAGE_BYTES);
        c.setMaxBinaryMessageBufferSize(64 * 1024);
        return c;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/edge/v1/ws").addInterceptors(new HandshakeInterceptor() {
            @Override
            public boolean beforeHandshake(ServerHttpRequest req, ServerHttpResponse res, WebSocketHandler h, Map<String, Object> attributes) {
                var device = auth.resolve(name -> req.getHeaders().getFirst(name));
                if (device.isEmpty()) {
                    if (auth.noLongerActive(name -> req.getHeaders().getFirst(name))) {
                        // Let it in only to tell it, with the close code it understands.
                        attributes.put(EdgeSyncHandler.NOT_ACTIVE, Boolean.TRUE);
                        return true;
                    }
                    res.setStatusCode(HttpStatus.FORBIDDEN);
                    return false;
                }
                attributes.put(EdgeSyncHandler.DEVICE, device.get());
                return true;
            }

            @Override
            public void afterHandshake(ServerHttpRequest req, ServerHttpResponse res, WebSocketHandler h, Exception e) {
            }
        });
    }
}
