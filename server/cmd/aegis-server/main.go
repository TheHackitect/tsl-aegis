package main

import (
	"context"
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/TheHackitect/tsl-aegis/server/internal/api"
	"github.com/TheHackitect/tsl-aegis/server/internal/config"
	"github.com/TheHackitect/tsl-aegis/server/internal/storage"
)

func main() {
	showVersion := flag.Bool("version", false, "Print TSL Aegis Server version and exit")
	flag.Parse()
	if *showVersion {
		fmt.Printf("TSL Aegis Server v%s — Thehackitect Solutions Limited (https://tslweb.site)\n", config.AppVersion)
		return
	}

	cfg, err := config.Load()
	if err != nil {
		log.Fatalf("config error: %v", err)
	}
	store, err := storage.Open(cfg.DataDir)
	if err != nil {
		log.Fatalf("database error: %v", err)
	}
	defer store.Close()

	srv, err := api.NewServer(cfg, store)
	if err != nil {
		log.Fatalf("server init error: %v", err)
	}

	httpServer := &http.Server{
		Addr:              cfg.BindAddr,
		Handler:           srv.Handler(),
		ReadHeaderTimeout: 15 * time.Second,
	}

	go func() {
		log.Printf("TSL Aegis Server v%s (Thehackitect Solutions Limited — https://tslweb.site) listening on %s", config.AppVersion, cfg.BindAddr)
		if err := httpServer.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Fatalf("http server error: %v", err)
		}
	}()

	stop := make(chan os.Signal, 1)
	signal.Notify(stop, syscall.SIGINT, syscall.SIGTERM)
	<-stop

	log.Println("Shutting down TSL Aegis Server gracefully...")
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	_ = httpServer.Shutdown(ctx)
}
