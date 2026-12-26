import { defineConfig, devices } from '@playwright/test';

export default defineConfig({
    testDir: 'tests',
    globalSetup: './tests/support/servers.ts',
    outputDir: 'build/test-results',
    reporter: [['list'], ['html', { outputFolder: 'build/reports/playwright', open: 'never' }]],
    fullyParallel: true,
    forbidOnly: true,
    timeout: 20_000,
    use: { trace: 'retain-on-failure' },
    projects: [
        { name: 'chromium', use: devices['Desktop Chrome'] },
        { name: 'firefox', use: devices['Desktop Firefox'] },
    ],
});
