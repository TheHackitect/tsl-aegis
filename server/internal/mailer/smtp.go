package mailer

import (
	"crypto/tls"
	"errors"
	"fmt"
	"net"
	"net/smtp"
	"strings"
	"time"
)

type SMTPConfig struct {
	Host     string `json:"host"`
	Port     int    `json:"port"`
	Username string `json:"username"`
	Password string `json:"password,omitempty"`
	From     string `json:"from"`
	UseTLS   bool   `json:"use_tls"`
}

func (c SMTPConfig) Configured() bool {
	return strings.TrimSpace(c.Host) != "" && c.Port > 0 && strings.TrimSpace(c.From) != ""
}

// SendMail delivers a plain/HTML multipart email via STARTTLS (587), implicit TLS (465), or plain SMTP.
func SendMail(cfg SMTPConfig, to, subject, bodyText string) error {
	if !cfg.Configured() {
		return errors.New("SMTP is not configured")
	}
	addr := net.JoinHostPort(cfg.Host, fmt.Sprintf("%d", cfg.Port))
	msg := buildMessage(cfg.From, to, subject, bodyText)

	dialer := &net.Dialer{Timeout: 12 * time.Second}
	var client *smtp.Client
	var err error

	if cfg.UseTLS && cfg.Port == 465 {
		conn, dialErr := tls.DialWithDialer(dialer, "tcp", addr, &tls.Config{
			ServerName: cfg.Host,
			MinVersion: tls.VersionTLS12,
		})
		if dialErr != nil {
			return fmt.Errorf("SMTP TLS dial failed: %w", dialErr)
		}
		client, err = smtp.NewClient(conn, cfg.Host)
	} else {
		conn, dialErr := dialer.Dial("tcp", addr)
		if dialErr != nil {
			return fmt.Errorf("SMTP dial failed: %w", dialErr)
		}
		client, err = smtp.NewClient(conn, cfg.Host)
		if err == nil && cfg.UseTLS {
			if ok, _ := client.Extension("STARTTLS"); ok {
				if tlsErr := client.StartTLS(&tls.Config{
					ServerName: cfg.Host,
					MinVersion: tls.VersionTLS12,
				}); tlsErr != nil {
					_ = client.Close()
					return fmt.Errorf("SMTP STARTTLS failed: %w", tlsErr)
				}
			}
		}
	}
	if err != nil {
		return fmt.Errorf("SMTP client init failed: %w", err)
	}
	defer client.Close()

	if cfg.Username != "" {
		auth := smtp.PlainAuth("", cfg.Username, cfg.Password, cfg.Host)
		if err := client.Auth(auth); err != nil {
			return fmt.Errorf("SMTP authentication failed: %w", err)
		}
	}
	if err := client.Mail(extractEmail(cfg.From)); err != nil {
		return fmt.Errorf("SMTP MAIL FROM failed: %w", err)
	}
	if err := client.Rcpt(extractEmail(to)); err != nil {
		return fmt.Errorf("SMTP RCPT TO failed: %w", err)
	}
	w, err := client.Data()
	if err != nil {
		return fmt.Errorf("SMTP DATA failed: %w", err)
	}
	if _, err := w.Write([]byte(msg)); err != nil {
		return fmt.Errorf("SMTP write failed: %w", err)
	}
	if err := w.Close(); err != nil {
		return fmt.Errorf("SMTP close data failed: %w", err)
	}
	return client.Quit()
}

func SendOTP(cfg SMTPConfig, to, purpose, code string) error {
	subject := fmt.Sprintf("TSL Aegis Security Code — %s", purpose)
	body := fmt.Sprintf(
		"TSL Aegis — Thehackitect Solutions Limited (https://tslweb.site)\r\n\r\n"+
			"Your one-time verification code for %s is:\r\n\r\n"+
			"    %s\r\n\r\n"+
			"This code expires in 10 minutes. If you did not request this code, secure your administrator account immediately.\r\n",
		purpose, code,
	)
	return SendMail(cfg, to, subject, body)
}

func buildMessage(from, to, subject, body string) string {
	return fmt.Sprintf(
		"From: %s\r\nTo: %s\r\nSubject: %s\r\nMIME-Version: 1.0\r\nContent-Type: text/plain; charset=\"UTF-8\"\r\nDate: %s\r\n\r\n%s",
		from, to, subject, time.Now().UTC().Format(time.RFC1123Z), body,
	)
}

func extractEmail(addr string) string {
	addr = strings.TrimSpace(addr)
	if i := strings.Index(addr, "<"); i != -1 {
		if j := strings.Index(addr[i:], ">"); j != -1 {
			return strings.TrimSpace(addr[i+1 : i+j])
		}
	}
	return addr
}
