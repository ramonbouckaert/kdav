/*
 * Long presses with a finger. Browsers on Android turn them into `contextmenu` events, but Safari on iPhones and iPads
 * does not, so this does. Whichever event comes first opens the menu.
 */

import { closeMenuOutside } from './menu';

/** In milliseconds, about as long as phones take. */
const DELAY = 500;

/** How many pixels a finger can move before it scrolls. */
const TOLERANCE = 10;

let timer: number | undefined;
let start = { x: 0, y: 0 };
/** Whether this touch has opened or closed a menu already, so that it must not also open a link. */
let isUsed = false;

const stopWaiting = () => clearTimeout(timer);

export function followLongPresses() {
    addEventListener('touchstart', ({ touches, target }) => {
        stopWaiting();
        isUsed = closeMenuOutside(target as Element);
        if (isUsed || touches.length > 1 || (target as Element).closest('#menu')) return;
        const { clientX, clientY } = touches[0];
        start = { x: clientX, y: clientY };
        timer = window.setTimeout(() => {
            const event = new MouseEvent('contextmenu', {
                button: 2, clientX, clientY, bubbles: true, cancelable: true,
            });
            isUsed = !target!.dispatchEvent(event);
        }, DELAY);
    }, { passive: true });

    addEventListener('touchmove', ({ touches }) => {
        const { clientX, clientY } = touches[0];
        if (Math.hypot(clientX - start.x, clientY - start.y) > TOLERANCE) stopWaiting();
    }, { passive: true });

    addEventListener('touchend', (event) => {
        stopWaiting();
        if (isUsed && event.cancelable) event.preventDefault(); // or a click would follow
        isUsed = false;
    }, { passive: false });

    addEventListener('touchcancel', () => {
        stopWaiting();
        isUsed = false;
    });

    addEventListener('contextmenu', (event) => {
        if (!event.isTrusted) return; // it is the one from here
        stopWaiting();
        if (!isUsed) return;
        event.preventDefault();
        event.stopImmediatePropagation(); // the menu is open already
    }, { capture: true });
}
