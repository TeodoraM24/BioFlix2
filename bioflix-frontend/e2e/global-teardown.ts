import { keepStack, removeStack } from './stack';

/** Removes the test stack with all its databases, so nothing the tests created is left anywhere. */
export default async function globalTeardown() {
  if (keepStack) {
    console.log('[e2e] E2E_KEEP_STACK=1 – the test stack keeps running');
    return;
  }
  removeStack();
}
