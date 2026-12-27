/* The box at the bottom, with the progress of uploads and with everything that has failed. */

import { element } from './dom';
import { Failure } from './webdav';

const message = element('p');
const progress = element('progress');
const failures = element('ul', { role: 'alert' });
const button = element('button', { type: 'button', onclick: () => cancel === null ? hideFailures() : cancel() });

export const statusBox = element('section', { id: 'status', hidden: true }, message, progress, failures, button);

/** Leaves as much room below the list as the box takes up, so that people can scroll every row out from behind it. */
new ResizeObserver(() => {
    const height = `${statusBox.offsetHeight}px`; // 0 while it is hidden
    document.body.style.paddingBottom = height;
    document.documentElement.style.scrollPaddingBottom = height; // for the arrow keys
}).observe(statusBox);

/** Stops what is in progress. If nothing is, this is null. */
let cancel: (() => void) | null = null;

export const isInProgress = () => cancel !== null;

function update() {
    message.hidden = progress.hidden = !isInProgress();
    button.textContent = isInProgress() ? 'Cancel' : 'Close';
    statusBox.hidden = !isInProgress() && failures.childElementCount === 0;
}

function hideFailures() {
    failures.replaceChildren();
    update();
}

/** Makes room for what comes of something that somebody does now. */
export function closeStatus() {
    listFailure = null;
    hideFailures();
}

/** Until [endProgress], people can see what happens and stop it with [onCancel]. */
export function startProgress(onCancel: () => void) {
    cancel = onCancel;
    closeStatus();
}

export function showProgress(text: string, done = 0, total = 0) {
    message.textContent = text;
    progress.max = total || 1;
    progress.value = done;
}

export function endProgress() {
    cancel = null;
    update();
}

function itemFor(name: string, failure: unknown): HTMLElement {
    if (!(failure instanceof Failure)) console.error(failure);
    const reason = failure instanceof Failure ? failure.message : 'It cannot be read.';
    return element('li', {}, element('b', { textContent: name }), ` ${reason}`);
}

/** Says why something that somebody wanted has not happened, until they close that or change something else. */
export function report(name: string, failure: unknown) {
    const item = itemFor(name, failure);
    if (failures.lastElementChild?.textContent !== item.textContent) failures.append(item); // or it would say it twice
    update();
}

/** Why the list is not current. If somebody has closed that, it is not in the box any more. */
let listFailure: HTMLElement | null = null;

/**
 * Says why the list could not be loaded, until [listIsCurrent] or until there is another reason. The page tries that
 * again by itself, so if somebody has closed the same reason, this does not show it again before [forgetClosed].
 */
export function reportList(name: string, failure: unknown) {
    const item = itemFor(name, failure);
    if (listFailure?.textContent === item.textContent) return;
    listFailure?.remove();
    listFailure = item;
    failures.append(item);
    update();
}

/** For when somebody wants to see something else in the list, and has to know if that fails for the same reason. */
export function forgetClosed() {
    if (!listFailure?.isConnected) listFailure = null;
}

export function listIsCurrent() {
    listFailure?.remove();
    listFailure = null;
    update();
}
