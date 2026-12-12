package hello;

import io.grpc.ServerBuilder;
import io.grpc.stub.StreamObserver;

/** 最简单的 gRPC 服务端：启动后等待客户端调用 SayHello。 */
public final class Server {

    private static final int PORT = 50051;

    public static void main(String[] args) throws Exception {
        io.grpc.Server server = ServerBuilder.forPort(PORT)
                .addService(new GreeterImpl())
                .build()
                .start();

        System.out.println("gRPC server started on port " + PORT);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("Shutting down gRPC server...");
            server.shutdown();
        }));

        server.awaitTermination();
    }

    private static final class GreeterImpl extends GreeterGrpc.GreeterImplBase {
        @Override
        public void sayHello(HelloRequest request, StreamObserver<HelloReply> responseObserver) {
            System.out.println("Received: " + request.getName());
            String greeting = "Hello, " + request.getName() + "!";
            responseObserver.onNext(HelloReply.newBuilder().setMessage(greeting).build());
            responseObserver.onCompleted();
        }
    }
}
