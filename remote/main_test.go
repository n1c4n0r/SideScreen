package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"fmt"
	"io"
	"net"
	"net/http/httptest"
	"testing"
	"time"

	"tailscale.com/net/netns"
	"tailscale.com/tstest/integration"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/logger"
)

func startControl(t *testing.T, requireAuth bool) *testcontrol.Server {
	netns.SetEnabled(false)
	t.Cleanup(func() { netns.SetEnabled(true) })
	control := &testcontrol.Server{
		DERPMap:     integration.RunDERPAndSTUN(t, logger.Discard, "127.0.0.1"),
		RequireAuth: requireAuth,
		Logf:        logger.Discard,
	}
	control.HTTPTestServer = httptest.NewUnstartedServer(control)
	control.HTTPTestServer.Start()
	t.Cleanup(control.HTTPTestServer.Close)
	return control
}

// start ejecuta el puente y devuelve sus avisos.
func start(t *testing.T, c config) <-chan event {
	ctx, cancel := context.WithCancel(context.Background())
	events := make(chan event, 100)
	done := make(chan struct{})
	go func() {
		defer close(done)
		if err := run(ctx, c, func(e event) { events <- e }); err != nil && ctx.Err() == nil {
			events <- event{State: stateError, Message: err.Error()}
		}
	}()
	t.Cleanup(func() {
		cancel()
		<-done
	})
	return events
}

func waitFor(t *testing.T, events <-chan event, state string) event {
	t.Helper()
	timeout := time.After(60 * time.Second)
	for {
		select {
		case e := <-events:
			if e.State == stateError && state != stateError {
				t.Fatalf("error esperando %q: %s", state, e.Message)
			}
			if e.State == state {
				return e
			}
		case <-timeout:
			t.Fatalf("no llegó el estado %q", state)
		}
	}
}

// startEcho hace de Side Screen en el Mac: devuelve todo lo que recibe.
func startEcho(t *testing.T) string {
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { listener.Close() })
	go func() {
		for {
			conn, err := listener.Accept()
			if err != nil {
				return
			}
			go func() {
				defer conn.Close()
				io.Copy(conn, conn)
			}()
		}
	}()
	return listener.Addr().String()
}

func TestTabletReachesTheMac(t *testing.T) {
	control := startControl(t, false)
	url := control.HTTPTestServer.URL
	mac := start(t, config{dir: t.TempDir(), hostname: "mac", controlURL: url, servePort: 54321, target: startEcho(t)})
	ip := waitFor(t, mac, stateRunning).IP

	tablet := start(t, config{dir: t.TempDir(), hostname: "tablet", controlURL: url, peer: ip + ":54321"})
	port := waitFor(t, tablet, stateConnected).Port

	conn, err := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", port))
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(30 * time.Second))
	sent := make([]byte, 5<<20)
	rand.Read(sent)
	go conn.Write(sent)
	received := make([]byte, len(sent))
	if _, err := io.ReadFull(conn, received); err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(sent, received) {
		t.Fatal("los datos llegaron cambiados")
	}
}

func TestAsksToSignInOnce(t *testing.T) {
	control := startControl(t, true)
	c := config{dir: t.TempDir(), hostname: "mac", controlURL: control.HTTPTestServer.URL, servePort: 54321, target: "127.0.0.1:1"}

	ctx, cancel := context.WithCancel(context.Background())
	events := make(chan event, 100)
	done := make(chan struct{})
	go func() {
		defer close(done)
		run(ctx, c, func(e event) { events <- e })
	}()
	login := waitFor(t, events, stateLogin)
	if !control.CompleteAuth(login.URL) {
		t.Fatalf("el servidor no reconoce la página %q", login.URL)
	}
	first := waitFor(t, events, stateRunning)
	cancel()
	<-done

	// La identidad queda guardada: la segunda vez entra sin preguntar.
	again := start(t, c)
	for e := range again {
		if e.State == stateLogin {
			t.Fatal("volvió a pedir iniciar sesión")
		}
		if e.State == stateRunning {
			if e.IP != first.IP {
				t.Fatalf("cambió la dirección: %s y %s", first.IP, e.IP)
			}
			return
		}
	}
}
