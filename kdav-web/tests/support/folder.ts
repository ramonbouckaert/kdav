import { chmod, mkdir, readdir, readFile, rename, rm, stat, utimes, writeFile } from 'node:fs/promises';
import { dirname, join } from 'node:path';

/** A folder that kdav serves and that only one test uses. This accesses it as another program would. */
export class Folder {
    readonly path: string;

    constructor(path: string) {
        this.path = path;
    }

    at = (name: string) => join(this.path, name);

    /** Writes a file, and creates the folders that it is in. */
    async write(name: string, content: string | Buffer = '', modified?: Date) {
        await mkdir(dirname(this.at(name)), { recursive: true });
        await writeFile(this.at(name), content);
        if (modified) await utimes(this.at(name), modified, modified);
    }

    /** Puts another file in the place of one, at once. With [write], it has another date for a moment. */
    async replace(name: string, content: string, modified: Date) {
        const other = new Folder(`${this.path} new`); // where nobody sees it
        await other.write('file', content, modified);
        await rename(other.at('file'), this.at(name));
        await other.delete();
    }

    read = (name: string) => readFile(this.at(name), 'utf8');

    create = (name: string) => mkdir(this.at(name), { recursive: true });

    delete = (name = '') => rm(this.at(name), { recursive: true });

    /** To the second. kdav keeps no more of what a client says, and adds a fraction of its own. */
    modified = async (name: string) => new Date(Math.floor((await stat(this.at(name))).mtimeMs / 1000) * 1000);

    chmod = (mode: number) => chmod(this.path, mode);

    /** The paths of everything in it, in alphabetical order. Those of folders end with a slash. */
    content = async (): Promise<string[]> => {
        const entries = await readdir(this.path, { recursive: true, withFileTypes: true });
        return entries.map((it) => {
            const path = join(it.parentPath, it.name).slice(this.path.length + 1);
            return it.isDirectory() ? `${path}/` : path;
        }).sort();
    };
}
