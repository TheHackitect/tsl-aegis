import path from 'path';
import { Client } from 'ssh2';
import type { ExecResult, RemoteExecutor, SSHConnectionConfig } from './types';

/**
 * Safely wraps any string in POSIX single quotes so bash performs ZERO
 * variable expansion ($1, $2, $(...), `...`, "...").
 */
export function shellSingleQuote(value: string): string {
  return "'" + value.replace(/'/g, "'\\''") + "'";
}

/**
 * Builds the exact remote shell invocation string sent over SSH.
 */
export function wrapRemoteBash(command: string, username: string, useSudoPassword = false): string {
  const quoted = shellSingleQuote(command);
  if (username === 'root') {
    return `bash -lc ${quoted}`;
  }
  if (useSudoPassword) {
    return `sudo -S -p '' bash -lc ${quoted}`;
  }
  return `sudo -n bash -lc ${quoted}`;
}

/**
 * SSHRemoteExecutor wraps ssh2 with strictly in-memory credentials (never persisted to disk).
 */
export class SSHRemoteExecutor implements RemoteExecutor {
  private client: Client;
  private username: string;
  private sudoPassword?: string;

  private constructor(client: Client, username: string, sudoPassword?: string) {
    this.client = client;
    this.username = username;
    this.sudoPassword = sudoPassword;
  }

  static connect(cfg: SSHConnectionConfig): Promise<SSHRemoteExecutor> {
    return new Promise((resolve, reject) => {
      const client = new Client();
      client
        .on('ready', () => resolve(new SSHRemoteExecutor(client, cfg.username, cfg.password)))
        .on('error', (err) => reject(err))
        .connect({
          host: cfg.host,
          port: cfg.port || 22,
          username: cfg.username,
          password: cfg.password,
          privateKey: cfg.privateKey,
          passphrase: cfg.passphrase,
          readyTimeout: 15000,
        });
    });
  }

  exec(command: string): Promise<ExecResult> {
    const useSudoPass = this.username !== 'root' && Boolean(this.sudoPassword);
    const wrapped = wrapRemoteBash(command, this.username, useSudoPass);
    return new Promise((resolve, reject) => {
      this.client.exec(wrapped, (err, stream) => {
        if (err) return reject(err);
        let stdout = '';
        let stderr = '';
        stream
          .on('close', (code: number) => resolve({ code: code ?? 0, stdout, stderr }))
          .on('data', (d: Buffer) => { stdout += d.toString('utf8'); })
          .stderr.on('data', (d: Buffer) => { stderr += d.toString('utf8'); });
        if (useSudoPass && this.sudoPassword) {
          stream.write(this.sudoPassword + '\n');
          stream.end();
        }
      });
    });
  }

  uploadFile(localPath: string, remotePath: string, mode = 0o755): Promise<void> {
    return new Promise((resolve, reject) => {
      this.client.sftp((err, sftp) => {
        if (err) return reject(err);
        const tmpPath = `/tmp/tsl-aegis-upload-${Date.now()}-${Math.random().toString(16).slice(2)}`;
        sftp.fastPut(localPath, tmpPath, async (putErr) => {
          sftp.end();
          if (putErr) return reject(putErr);
          const dir = path.posix.dirname(remotePath);
          const res = await this.exec(
            `mkdir -p ${shellSingleQuote(dir)} && mv ${shellSingleQuote(tmpPath)} ${shellSingleQuote(remotePath)} && chmod ${mode.toString(8)} ${shellSingleQuote(remotePath)}`
          );
          if (res.code !== 0) {
            await this.exec(`rm -f ${shellSingleQuote(tmpPath)}`).catch(() => {});
            return reject(new Error(res.stderr || 'Failed to move uploaded file'));
          }
          resolve();
        });
      });
    });
  }

  async writeText(remotePath: string, content: string, mode = 0o600): Promise<void> {
    const dir = path.posix.dirname(remotePath);
    const b64 = Buffer.from(content, 'utf8').toString('base64');
    const res = await this.exec(
      `mkdir -p ${shellSingleQuote(dir)} && printf '%s' ${shellSingleQuote(b64)} | base64 -d > ${shellSingleQuote(remotePath)} && chmod ${mode.toString(8)} ${shellSingleQuote(remotePath)}`
    );
    if (res.code !== 0) {
      throw new Error(res.stderr || `Failed writing ${remotePath}`);
    }
  }

  close() {
    this.client.end();
  }
}
