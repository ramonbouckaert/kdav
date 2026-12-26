import { defineConfig, type Plugin } from 'vite';

/** A running kdav, for `npm run dev`. */
const kdav = process.env.KDAV_URL ?? 'http://localhost:8080';

/** Where the source files are in `npm run dev`. Everything else comes from kdav, which reserves names like this. */
const sources = '/.kdav-dev/';

/** Shows the folders of kdav, but with the style and the script from here. */
const foldersOfKdav: Plugin = {
    name: 'folders-of-kdav',
    apply: 'serve',
    configureServer({ middlewares }) {
        middlewares.use(async ({ method, url = '/', headers }, response, next) => {
            // Vite prints this address, but the folders are at the root.
            if (url === sources) return response.writeHead(302, { Location: '/' }).end();
            const isPage = headers.accept?.includes('text/html') && url.replace(/\?.*/, '').endsWith('/');
            if (method !== 'GET' || !isPage) return next();
            const { authorization } = headers;
            const page = await fetch(kdav + url, { headers: authorization ? { authorization } : {} }).catch(() => null);
            if (!page?.ok) return next(); // so the browser gets the answer of kdav itself, like a question for a login
            const html = (await page.text())
                .replace(/[^"]*\/\.kdav-listing\/[^"]*\.css(?=")/, `${sources}src/style.css`)
                .replace(/[^"]*\/\.kdav-listing\/[^"]*\.js(?=")/, `${sources}src/main.ts`)
                .replace('<head>', `<head><script type="module" src="${sources}@vite/client"></script>`);
            response.setHeader('Content-Type', 'text/html; charset=UTF-8').end(html);
        });
    },
};

export default defineConfig(({ command }) => ({
    base: command === 'serve' ? sources : './', // kdav puts the right path in front, which it only knows by then
    build: {
        outDir: 'build/dist',
        // The pictures for files are in the style. Browsers would only ask for them after they have that and the list.
        // The one of the drive is in the page itself, which browsers do not keep, so it has a URL of its own.
        assetsInlineLimit: (file) => !file.endsWith('/drive.webp'),
        modulePreload: false,
    },
    plugins: [foldersOfKdav],
    server: {
        proxy: { [`^(?!${sources.replaceAll('.', '\\.')})`]: kdav },
    },
}));
