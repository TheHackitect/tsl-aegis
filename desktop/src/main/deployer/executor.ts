import { Client } from 'ssh2';
import type { ExecResult, RemoteExecutor, SSHConnectionConfig } from './types';

/**
 * SSHRemoteExecutor wraps ssh2 with strictly in-memory credentials (never persisted to disk).
 */
export class SSHRemoteExecutor implements RemoteExecutor {
  private client: Client;
  private sudoPrefix: string;

  private constructor(client: Client, username: string) {
    this.client = client;
    this.sudoPrefix = username === 'root' ? '' : 'sudo -n ';
  }

  static connect(cfg: SSHConnectionConfig): Promise<SSHRemoteExecutor> {
    return new Promise((resolve, reject) => {
      const client = new Client();
      client
        .on('ready', () => resolve(new SSHRemoteExecutor(client, cfg.username)))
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
    const wrapped = this.sudoPrefix ? `${this.sudoPrefix}bash -lc ${JSON.stringify(command)}` : `bash -lc ${JSON.stringify(command)}`;
    return new Promise((resolve, reject) => {
      this.client.exec(wrapped, (err, stream) => {
        if (err) return reject(err);
        let stdout = '';
        let stderr = '';
        stream
          .on('close', (code: number) => resolve({ code: code ?? 0, stdout, stderr }))
          .on('data', (d: Buffer) => { stdout += d.toString('utf8'); })
          .stderr.on('data', (d: Buffer) => { stderr += d.toString('utf8'); });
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
          const res = await this.exec(`mv ${JSON.stringify(tmpPath)} ${JSON.stringify(remotePath)} && chmod ${mode.toString(8)} ${JSON.stringify(remotePath)}`);
          if (res.code !== 0) return reject(new Error(res.stderr || 'Failed to move uploaded file'));
          resolve();
        });
      });
    });
  }

  async writeText(remotePath: string, content: string, mode = 0o600): Promise<void> {
    const b64 = Buffer.from(content, 'utf8').toString('base64');
    const res = await this.exec(
      `mkdir -p "$(dirname ${JSON.stringify(remotePath)})" && printf '%s' ${JSON.stringify(b64)} | base64 -d > ${JSON.stringify(remotePath)} && chmod ${mode.toString(8)} ${JSON.stringify(remotePath)}`
    );
    if (res.code !== 0) {
      throw new Error(res.stderr || `Failed writing ${remotePath}`);
    }
  }

  close() {
    this.client.end();
  }
}
