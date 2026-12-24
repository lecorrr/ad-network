package dev.tkachuk.adnet;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.util.stream.Collectors.toList;

import dev.tkachuk.adnet.http.ContentType;
import dev.tkachuk.adnet.http.HttpServer;
import dev.tkachuk.adnet.http.HttpStatus;
import dev.tkachuk.adnet.loop.EventLoop;
import dev.tkachuk.adnet.loop.TcpSettings;
import io.activej.eventloop.Eventloop;
import io.activej.http.ContentTypes;
import io.activej.http.HttpHeaderValue;
import io.activej.http.HttpHeaders;
import io.activej.net.PrimaryServer;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.ServerChannel;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.epoll.EpollIoHandler;
import io.netty.channel.epoll.EpollServerSocketChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.DefaultHttpHeadersFactory;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeadersFactory;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.AsciiString;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

/**
 * The same small answer from five HTTP servers, to be compared with adstorm. Each has one thread that accepts
 * connections and the given number of threads that serve them. Ours and the JDK's also send the date.
 *
 * <pre>java -cp benchmarks/target/benchmarks-0.1.0.jar dev.tkachuk.adnet.HttpServers netty 9000 2</pre>
 */
public final class HttpServers {

    /** About as long as the answer to a page that asks for an ad. */
    private static final byte[] BODY = "0123456789".repeat(40).getBytes(US_ASCII);

    private interface Kind {
        void start(InetSocketAddress address, int threads) throws Exception;
    }

    private HttpServers() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 3) {
            throw new IllegalArgumentException(
                    "usage: HttpServers <ours|netty|netty-epoll|activej|jdk> <port> <threads>");
        }
        Kind kind = switch (arguments[0]) {
            case "ours" -> HttpServers::ours;
            case "netty" ->
                (address, threads) -> netty(NioIoHandler.newFactory(), NioServerSocketChannel.class, address, threads);
            case "netty-epoll" ->
                (address, threads) ->
                        netty(EpollIoHandler.newFactory(), EpollServerSocketChannel.class, address, threads);
            case "activej" -> HttpServers::activej;
            case "jdk" -> HttpServers::jdk;
            default -> throw new IllegalArgumentException("no such server: " + arguments[0]);
        };
        kind.start(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), Integer.parseInt(arguments[1])),
                Integer.parseInt(arguments[2]));
        System.out.println(arguments[0] + " is ready");
    }

    private static void ours(InetSocketAddress address, int threads) throws IOException {
        List<EventLoop> loops = IntStream.range(0, threads)
                .mapToObj(i -> EventLoop.start("http-" + i))
                .toList();
        ByteBuffer body = ByteBuffer.wrap(BODY);
        HttpServer.start(
                address,
                EventLoop.start("acceptor"),
                loops,
                TcpSettings.defaults(),
                System::currentTimeMillis,
                loop -> (request, response) -> response.send(HttpStatus.OK, ContentType.TEXT, body.duplicate()));
    }

    private static void netty(
            IoHandlerFactory io, Class<? extends ServerChannel> channel, InetSocketAddress address, int threads)
            throws InterruptedException {
        ByteBuf body = Unpooled.unreleasableBuffer(
                        Unpooled.directBuffer(BODY.length).writeBytes(BODY))
                .asReadOnly();
        new ServerBootstrap()
                .group(new MultiThreadIoEventLoopGroup(1, io), new MultiThreadIoEventLoopGroup(threads, io))
                .channel(channel)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel connection) {
                        connection.pipeline().addLast(new HttpServerCodec(), new NettyHandler(body));
                    }
                })
                .bind(address)
                .sync();
    }

    private static final class NettyHandler extends SimpleChannelInboundHandler<HttpObject> {

        private static final HttpHeadersFactory UNCHECKED =
                DefaultHttpHeadersFactory.headersFactory().withValidation(false);
        private static final AsciiString TYPE = AsciiString.cached("text/plain; charset=utf-8");
        private static final AsciiString LENGTH = AsciiString.cached(Integer.toString(BODY.length));

        private final ByteBuf body;

        NettyHandler(ByteBuf body) {
            this.body = body;
        }

        @Override
        protected void channelRead0(ChannelHandlerContext context, HttpObject message) {
            if (message instanceof HttpRequest request) {
                // The headers are constants, so nobody has to check them, and the length is written once.
                DefaultFullHttpResponse response = new DefaultFullHttpResponse(
                        HttpVersion.HTTP_1_1, HttpResponseStatus.OK, body.duplicate(), UNCHECKED, UNCHECKED);
                response.headers().set(HttpHeaderNames.CONTENT_TYPE, TYPE).set(HttpHeaderNames.CONTENT_LENGTH, LENGTH);
                if (HttpUtil.isKeepAlive(request)) {
                    var _ = context.write(response, context.voidPromise());
                } else {
                    var _ = context.write(response).addListener(ChannelFutureListener.CLOSE);
                }
            }
        }

        @Override
        public void channelReadComplete(ChannelHandlerContext context) {
            context.flush();
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext context, Throwable cause) {
            var _ = context.close();
        }
    }

    private static void activej(InetSocketAddress address, int threads) throws Exception {
        HttpHeaderValue type = HttpHeaderValue.ofContentType(ContentTypes.PLAIN_TEXT_UTF_8);
        List<io.activej.http.HttpServer> workers = IntStream.range(0, threads)
                .mapToObj(i -> {
                    Eventloop loop = activejLoop("http-" + i);
                    return io.activej.http.HttpServer.builder(
                                    loop,
                                    request -> io.activej.http.HttpResponse.ok200()
                                            .withHeader(HttpHeaders.CONTENT_TYPE, type)
                                            .withBody(BODY)
                                            .toPromise())
                            .build();
                })
                .collect(toList());
        Eventloop acceptor = activejLoop("acceptor");
        PrimaryServer server = PrimaryServer.builder(acceptor, workers)
                .withListenAddress(address)
                .build();
        acceptor.submit(server::listen).get();
    }

    private static Eventloop activejLoop(String name) {
        Eventloop loop = Eventloop.builder().withThreadName(name).build();
        loop.keepAlive(true);
        Thread.ofPlatform().name(name).start(loop);
        return loop;
    }

    private static void jdk(InetSocketAddress address, int threads) throws IOException {
        System.setProperty("sun.net.httpserver.nodelay", "true");
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(address, 1024);
        server.setExecutor(Executors.newFixedThreadPool(threads));
        server.createContext("/", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            exchange.sendResponseHeaders(200, BODY.length);
            exchange.getResponseBody().write(BODY);
            exchange.close();
        });
        server.start();
    }
}
