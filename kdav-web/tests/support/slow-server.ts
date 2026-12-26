import { once } from 'node:events';
import { createServer, request, type Server } from 'node:http';
import type { AddressInfo } from 'node:net';

/**
 * Stands between the browser and kdav like a bad network. It can stop receiving an upload halfway, so that the browser
 * really sees how far it is, and it can drop connections.
 */
export class SlowServer {
    readonly url: string;
    private readonly server: Server;
    private resume: (() => void) | null = null;
    private stopped: Promise<void> | null = null;

    private constructor(server: Server) {
        this.server = server;
        this.url = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
    }

    static async start(target: string): Promise<SlowServer> {
        const server = createServer(async (incoming, outgoing) => {
            const { method, url, headers } = incoming;
            const forwarded = request(target + url, { method, headers }, (response) => {
                outgoing.writeHead(response.statusCode!, response.headers);
                outgoing.flushHeaders();
                response.pipe(outgoing);
            });
            forwarded.on('error', () => outgoing.destroy());
            outgoing.on('close', () => forwarded.destroy());
            if (method === 'PUT') await slow.stopped;
            incoming.pipe(forwarded);
        });
        server.listen(0, '127.0.0.1');
        await once(server, 'listening');
        const slow = new SlowServer(server);
        return slow;
    }

    /** Takes no more of any upload than what fits into the buffers of the connection. */
    stopUploads() {
        const { promise, resolve } = Promise.withResolvers<void>();
        this.stopped = promise;
        this.resume = resolve;
    }

    resumeUploads() {
        this.resume?.();
        this.stopped = null;
    }

    /** Loses all connections. The browser can make new ones. */
    disconnect() {
        this.server.closeAllConnections();
    }

    /** Loses all connections, and takes no new ones. */
    close() {
        this.server.close();
        this.disconnect();
        this.resumeUploads();
    }
}
