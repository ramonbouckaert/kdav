import { type ChildProcess, spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { once } from 'node:events';
import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir, userInfo } from 'node:os';
import { join, resolve } from 'node:path';

/** The password of every user. */
export const PASSWORD = 'secret';

/** Users by name, with what each of them may do. Without that, it is everything. */
const allowed = {
    alice: undefined,
    adder: ['read', 'write-content', 'write-properties', 'bind'],
    remover: ['read', 'write-content', 'write-properties', 'unbind'],
    reader: ['read'],
};

const program = resolve(import.meta.dirname, '../../../kdav-server/build/install/kdav-server/bin/kdav-server');

const users = Object.entries(allowed).map(([name, actions]) => ({
    name,
    linuxUser: userInfo().username,
    password: { 'SHA-256': createHash('sha256').update(`${name}:kdav:${PASSWORD}`).digest('hex') },
    allow: actions && [{ actions }],
}));

/** Starts kdav, and returns its URL when it is ready. */
async function start(server: ChildProcess): Promise<string> {
    let output = '';
    return new Promise((resolve, reject) => {
        const read = (some: Buffer) => {
            output += some;
            const url = /Responding at (http:\S+)/.exec(output)?.[1];
            if (url !== undefined) resolve(url);
        };
        server.stdout!.on('data', read);
        server.stderr!.on('data', read);
        server.on('error', reject);
        server.on('exit', () => reject(new Error(`kdav does not start. ${output}`)));
    });
}

/** Runs two real servers for all tests, which serve the same directory: one without users, and one with them. */
export default async function startServers() {
    const root = await mkdtemp(join(process.env.KDAV_TEST_ROOT ?? '/kdavtest', 'web-'));
    const work = await mkdtemp(join(tmpdir(), 'kdav-web-'));
    const servers: ChildProcess[] = [];

    const stop = async () => {
        await Promise.all(servers.filter((it) => it.exitCode === null && it.kill()).map((it) => once(it, 'exit')));
        await Promise.all([root, work].map((it) => rm(it, { recursive: true, force: true })));
    };
    const serve = async (name: string, settings: object) => {
        const config = join(work, `${name}.json`);
        await writeFile(config, JSON.stringify({ root, port: 0, ...settings }), { mode: 0o600 });
        const server = spawn(program, [config]);
        servers.push(server);
        return start(server);
    };
    try {
        process.env.KDAV_ROOT = root;
        [process.env.KDAV_OPEN, process.env.KDAV_WITH_USERS] =
            await Promise.all([serve('open', {}), serve('users', { users })]);
    } catch (failure) {
        await stop();
        throw failure;
    }
    return stop;
}
