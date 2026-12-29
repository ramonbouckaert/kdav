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
    readonly search: Locator;
    /** What the page says about the results of a search. */
    readonly note: Locator;
    readonly menu: Locator;
    readonly menuItems: Locator;

    constructor(page: Page, url: string) {
        this.page = page;
        this.url = url;
        this.rows = page.locator('#list tbody tr:not(.parent)');
        this.status = page.locator('#status');
        this.failures = page.getByRole('alert').getByRole('listitem');
        this.dialog = page.getByRole('dialog');
        this.picker = page.locator('input[type=file]');
        this.search = page.getByRole('textbox', { name: 'Search this folder' });
        this.note = page.locator('#note');
        this.menu = page.getByRole('menu');
        this.menuItems = page.getByRole('menuitem');
    }

    /** Opens the page, and waits until it hears of changes: after that, it loads the list once. */
    async open(query = '') {
        const isCurrent = this.page.waitForResponse((it) => isRefresh(it.request()));
        await this.page.goto(this.url + query);
        await (await isCurrent).finished();
    }

    /** The names in the list, from top to bottom. */
    names = () => this.rows.locator('td:first-child a');

    /** The names of the selected entries, from top to bottom. */
    selected = () => this.page.locator('#list tr[aria-selected="true"] td:first-child a');

    row = (name: string) => this.rows.filter({
        has: this.page.locator('a').filter({ hasText: new RegExp(`^${RegExp.escape(name)}/?$`) }),
    });

    size = (name: string) => this.row(name).locator('td').nth(1);

    date = (name: string) => this.row(name).locator('td').nth(2);

    button = (name: string) => this.page.getByRole('button', { name, exact: true });

    /** Opens the menu for what has this [name], or else for the folder. */
    openMenu = (name?: string) =>
        (name === undefined ? this.page.locator('h1') : this.row(name)).click({ button: 'right' });

    /** Chooses an [item] in the menu for what has this [name], or else for the folder. */
    async choose(item: string, name?: string) {
        await this.openMenu(name);
        await this.menu.getByRole('menuitem', { name: item, exact: true }).click();
    }

    /** Chooses a button in the question that is open. */
    answer = (button: string) => this.dialog.getByRole('button', { name: button, exact: true }).click();

    async addFolder(name: string) {
        await this.choose('New folder');
        await this.dialog.getByRole('textbox').fill(name);
        await this.answer('Create');
    }

    async rename(name: string, newName: string) {
        await this.choose('Rename', name);
        await this.dialog.getByRole('textbox').fill(newName);
        await this.answer('Rename');
    }

    async remove(name: string) {
        await this.choose('Delete', name);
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

    /** Drags a file or some text onto the page, and drops it. Says for each of the two whether the browser may act. */
    drop = (what: 'file' | 'text') => this.page.evaluate((what) => {
        const dataTransfer = new DataTransfer();
        if (what === 'file') dataTransfer.items.add(new File(['x'], 'a'));
        else dataTransfer.setData('text/plain', 'x');
        return ['dragover', 'drop'].map((type) =>
            document.body.dispatchEvent(new DragEvent(type, { dataTransfer, bubbles: true, cancelable: true })));
    }, what);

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

/** Runs in the page. Says whether a right click on this [place] opens the menu of the browser, without opening it. */
export const isMenuLeftToBrowser = (place: Element, shiftKey: boolean | void) =>
    place.dispatchEvent(new MouseEvent('contextmenu', {
        button: 2, shiftKey: shiftKey === true, bubbles: true, cancelable: true,
    }));
