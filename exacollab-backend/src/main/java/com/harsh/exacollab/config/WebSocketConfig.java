package com.harsh.exacollab.config;

import com.harsh.exacollab.security.RoomStompSubProtocolErrorHandler;
import com.harsh.exacollab.security.StompSecurityChannelInterceptor;
import com.harsh.exacollab.security.WsAuthHandshakeInterceptor;
import com.harsh.exacollab.security.WsPrincipalHandshakeHandler;
import com.harsh.exacollab.security.WsTransportSessionTracker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final CorsConfig corsConfig;
    private final WsAuthHandshakeInterceptor wsAuthHandshakeInterceptor;
    private final WsPrincipalHandshakeHandler wsPrincipalHandshakeHandler;
    private final StompSecurityChannelInterceptor stompSecurityChannelInterceptor;
    private final WsTransportSessionTracker wsTransportSessionTracker;
    private final RoomStompSubProtocolErrorHandler roomStompSubProtocolErrorHandler;

    public WebSocketConfig(
            CorsConfig corsConfig,
            WsAuthHandshakeInterceptor wsAuthHandshakeInterceptor,
            WsPrincipalHandshakeHandler wsPrincipalHandshakeHandler,
            StompSecurityChannelInterceptor stompSecurityChannelInterceptor,
            WsTransportSessionTracker wsTransportSessionTracker) {
        this(
                corsConfig,
                wsAuthHandshakeInterceptor,
                wsPrincipalHandshakeHandler,
                stompSecurityChannelInterceptor,
                wsTransportSessionTracker,
                new RoomStompSubProtocolErrorHandler()
        );
    }

    @Autowired
    public WebSocketConfig(
            CorsConfig corsConfig,
            WsAuthHandshakeInterceptor wsAuthHandshakeInterceptor,
            WsPrincipalHandshakeHandler wsPrincipalHandshakeHandler,
            StompSecurityChannelInterceptor stompSecurityChannelInterceptor,
            WsTransportSessionTracker wsTransportSessionTracker,
            RoomStompSubProtocolErrorHandler roomStompSubProtocolErrorHandler) {
        this.corsConfig = corsConfig;
        this.wsAuthHandshakeInterceptor = wsAuthHandshakeInterceptor;
        this.wsPrincipalHandshakeHandler = wsPrincipalHandshakeHandler;
        this.stompSecurityChannelInterceptor = stompSecurityChannelInterceptor;
        this.wsTransportSessionTracker = wsTransportSessionTracker;
        this.roomStompSubProtocolErrorHandler = roomStompSubProtocolErrorHandler;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        String[] origins = corsConfig.getAllowedOrigins().toArray(new String[0]);
        registry.setErrorHandler(roomStompSubProtocolErrorHandler);
        registry.addEndpoint("/ws")
                .setHandshakeHandler(wsPrincipalHandshakeHandler)
                .addInterceptors(wsAuthHandshakeInterceptor)
                .setAllowedOrigins(origins);
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        ThreadPoolTaskScheduler heartbeatScheduler = new ThreadPoolTaskScheduler();
        heartbeatScheduler.setPoolSize(1);
        heartbeatScheduler.setThreadNamePrefix("ws-heartbeat-");
        heartbeatScheduler.initialize();

        registry.enableSimpleBroker("/topic")
                .setHeartbeatValue(new long[]{10_000L, 10_000L})
                .setTaskScheduler(heartbeatScheduler);
        registry.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(stompSecurityChannelInterceptor);
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registry) {
        registry.addDecoratorFactory(wsTransportSessionTracker);
        registry.setMessageSizeLimit(512 * 1024);
        registry.setSendBufferSizeLimit(2 * 1024 * 1024);
        registry.setSendTimeLimit(20_000);
    }
}
