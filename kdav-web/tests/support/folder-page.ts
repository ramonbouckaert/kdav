import type { Locator, Page, Request, Route } from '@playwright/test';

/** What people see of a folder, and what they can do there. */
export class FolderPage {
    readonly page: Page;
    /** Without a query. */
    readonly url: string;
    readonly rows: Locator;
    readonly status: Locator;
    readonly failures: Locator;
    readonly dialog: Locator;
    readonly picker: Locator;

    constructor(page: Page, url: string) {
        this.page = page;
        this.url = url;
        this.rows = page.locator('#list tbody tr:not(.parent)');
        this.status = page.locator('#status');
        this.failures = page.getByRole('alert').getByRole('listitem');
        this.dialog = page.getByRole('dialog');
        this.picker = page.locator('input[type=file]');
    }

    /** Opens the page, and waits until it hears of changes: after that, it loads the list once. */
    async open(query = '') {
        const isCurrent = this.page.waitForResponse((it) => isRefresh(it.request()));
        await this.page.goto(this.url + query);
        await (await isCurrent).finished();
    }

    /** The names in the list, from top to bottom. */
    names = () => this.rows.locator('td.link a');

    row = (name: string) => this.rows.filter({ has: this.page.locator(`a[title=${JSON.stringify(name)}]`) });

    button = (name: string) => this.page.getByRole('button', { name, exact: true });

    /** Chooses a button in the question that is open. */
    answer = (button: string) => this.dialog.getByRole('button', { name: button, exact: true }).click();

    async addFolder(name: string) {
        await this.button('New folder').click();
        await this.dialog.getByRole('textbox').fill(name);
        await this.answer('Create');
    }

    async rename(name: string, newName: string) {
        await this.button(`Rename ${name}`).click();
        await this.dialog.getByRole('textbox').fill(newName);
        await this.answer('Rename');
    }

    async remove(name: string) {
        await this.button(`Delete ${name}`).click();
        await this.answer('Delete');
    }

    /** Records the requests from now on that have this [method], or all but those that wait for changes. */
    requests(method?: string): Request[] {
        const requests: Request[] = [];
        this.page.on('request', (it) => {
            if (method === undefined ? !isWatching(it) : it.method() === method) requests.push(it);
        });
        return requests;
    }

    /** Has [handler] answer the requests of the script that have this [method]. */
    async intercept(method: string, handler: (route: Route) => unknown) {
        await this.page.route(({ search }) => !search.includes('action=watch'), async (route) => {
            const request = route.request();
            if (request.method() !== method || request.isNavigationRequest()) return route.fallback();
            await handler(route);
        });
    }

    /** Keeps the next requests with this [method] waiting until the function that this returns is called. */
    async hold(method: string): Promise<() => void> {
        const { promise, resolve } = Promise.withResolvers<void>();
        await this.intercept(method, async (route) => {
            await promise;
            await route.fallback();
        });
        return resolve;
    }

    /** Pretends that somebody goes to another tab, or comes back. A test cannot really do that. */
    async setVisible(isVisible: boolean) {
        await this.page.evaluate((visibilityState) => {
            Object.defineProperty(document, 'visibilityState', { value: visibilityState, configurable: true });
            document.dispatchEvent(new Event('visibilitychange'));
        }, isVisible ? 'visible' : 'hidden');
    }

    /** Drops files that a script has made, which works in every browser. */
    async dropFiles(files: Record<string, string>) {
        const dataTransfer = await this.page.evaluateHandle((files) => {
            const data = new DataTransfer();
            for (const [name, content] of Object.entries(files)) data.items.add(new File([content], name));
            return data;
        }, files);
        await this.page.dispatchEvent('body', 'dragover', { dataTransfer });
        await this.page.dispatchEvent('body', 'drop', { dataTransfer });
    }

    /** Drops files and folders from the disk, as the file manager would. Only Chromium lets a test do that. */
    async dropFromDisk(...paths: string[]) {
        const browser = await this.page.context().newCDPSession(this.page);
        const data = { items: [], files: paths, dragOperationsMask: 1 };
        for (const type of ['dragEnter', 'dragOver', 'drop'] as const) {
            await browser.send('Input.dispatchDragEvent', { type, x: 300, y: 300, data });
        }
    }
}

/** Whether the script loads the list with this. */
export const isRefresh = (request: Request) =>
    request.method() === 'GET' && request.resourceType() === 'fetch' && !isWatching(request);

export const isWatching = (request: Request) => request.url().endsWith('?action=watch');
