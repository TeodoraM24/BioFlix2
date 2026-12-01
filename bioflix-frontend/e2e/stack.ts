import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

/**
 * The tests run against their own copy of BioFlix: the root docker-compose.yml under another project name, with
 * other host ports and its own volumes. Your normal stack (project "bioflix") is never touched, and everything the
 * tests create disappears with "down -v" afterwards.
 */
export const E2E_PROJECT = 'bioflix-e2e';

export const E2E_PORTS = {
  gateway: Number(process.env.E2E_GATEWAY_PORT ?? 18090),
  rabbitUi: Number(process.env.E2E_RABBITMQ_UI_PORT ?? 25672),
  mailpitUi: Number(process.env.E2E_MAILPIT_UI_PORT ?? 18025),
  frontend: Number(process.env.E2E_FRONTEND_PORT ?? 5174),
};

/** E2E_KEEP_STACK=1 leaves the test stack running after the tests (faster reruns, or to look around in it). */
export const keepStack = process.env.E2E_KEEP_STACK === '1';

const repoRoot = fileURLToPath(new URL('../../', import.meta.url));

function compose(...args: string[]) {
  execFileSync('docker', ['compose', '-p', E2E_PROJECT, ...args], {
    cwd: repoRoot,
    stdio: 'inherit',
    env: {
      ...process.env,
      GATEWAY_PORT: String(E2E_PORTS.gateway),
      RABBITMQ_UI_PORT: String(E2E_PORTS.rabbitUi),
      MAILPIT_UI_PORT: String(E2E_PORTS.mailpitUi),
      // The test frontend runs on its own port; the gateway rejects POSTs (e.g. login) from origins it doesn't know
      CORS_ALLOWED_ORIGINS: `http://localhost:${E2E_PORTS.frontend}`,
    },
  });
}

/**
 * RabbitMQ first and on its own: when it starts together with everything else it sometimes cannot read its own
 * .erlang.cookie (eacces) and exits, which blocks every service. Alone it starts reliably; it gets 3 attempts.
 * Then the rest; --wait returns when every container is running/healthy and fails if one exits.
 */
export function startStack() {
  console.log(`[e2e] starting the test stack "${E2E_PROJECT}" (gateway on ${E2E_PORTS.gateway})`);
  for (let attempt = 1; ; attempt++) {
    try {
      compose('up', '-d', '--wait', '--wait-timeout', '120', 'rabbitmq');
      break;
    } catch (e) {
      if (attempt === 3) throw e;
      console.log(`[e2e] RabbitMQ did not start (attempt ${attempt}) – trying again`);
      compose('rm', '-f', '-s', '-v', 'rabbitmq');
    }
  }
  compose('up', '--build', '-d', '--wait', '--wait-timeout', '300');
}

export function removeStack() {
  console.log(`[e2e] removing the test stack "${E2E_PROJECT}" and all its data`);
  compose('down', '-v', '--remove-orphans');
}
