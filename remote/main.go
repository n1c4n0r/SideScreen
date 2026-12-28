// sidescreen-remote conecta la tablet con el Mac desde cualquier red, con el
// motor de Tailscale dentro y sin instalar nada más. Las dos apps llevan este
// mismo programa y lo arrancan como proceso hijo:
//
//   - En el Mac (-serve) escucha en la red privada y pasa cada conexión al
//     servidor de Side Screen.
//   - En la tablet (-peer) abre una conexión con el Mac y la ofrece en un puerto
//     local. Sirve para una sola conexión y termina con ella.
//
// Informa por la salida estándar, con un objeto JSON por línea (event), y
// termina cuando se cierra su entrada estándar, es decir, cuando muere la app.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"os"
	"sync"
	"time"

	"tailscale.com/client/local"
	"tailscale.com/envknob"
	"tailscale.com/ipn"
	"tailscale.com/tsnet"
)

type config struct {
	dir        string
	hostname   string
	controlURL string // vacío salvo en las pruebas
	servePort  int
	target     string
	peer       string
}

const (
	stateStarting  = "starting"
	stateLogin     = "login"     // hay que abrir url en un navegador
	stateApproval  = "approval"  // un administrador debe aprobar el equipo
	stateRunning   = "running"   // dentro de la red, con la dirección ip
	stateConnected = "connected" // solo con -peer: el Mac responde en 127.0.0.1:port
	stateError     = "error"
)

type event struct {
	State   string `json:"state"`
	URL     string `json:"url,omitempty"`
	IP      string `json:"ip,omitempty"`
	Port    int    `json:"port,omitempty"`
	Message string `json:"message,omitempty"`
}

const (
	pollInterval = 500 * time.Millisecond
	// Recién arrancado, encontrar al otro equipo puede llevar unos segundos.
	peerTimeout = 40 * time.Second
	dialTimeout = 10 * time.Second
	// La app se conecta en cuanto recibe el puerto.
	acceptTimeout = 30 * time.Second
)

func main() {
	var c config
	flag.StringVar(&c.dir, "dir", "", "carpeta para la identidad de este equipo")
	flag.StringVar(&c.hostname, "hostname", "sidescreen", "nombre de este equipo en la red privada")
	flag.IntVar(&c.servePort, "serve", 0, "puerto en el que escuchar dentro de la red privada")
	flag.StringVar(&c.target, "target", "", "dirección local que recibe las conexiones de -serve")
	flag.StringVar(&c.peer, "peer", "", "dirección del Mac en la red privada, como 100.64.0.1:54321")
	flag.Parse()

	ctx, cancel := context.WithCancel(context.Background())
	go func() {
		io.Copy(io.Discard, os.Stdin)
		cancel()
	}()

	out := json.NewEncoder(os.Stdout)
	err := run(ctx, c, func(e event) { out.Encode(e) })
	if err != nil && ctx.Err() == nil {
		out.Encode(event{State: stateError, Message: err.Error()})
		os.Exit(1)
	}
}

func run(ctx context.Context, c config, report func(event)) error {
	if c.dir == "" || (c.servePort == 0) == (c.peer == "") {
		return errors.New("hace falta -dir y uno de -serve o -peer")
	}
	if err := os.MkdirAll(c.dir, 0o700); err != nil {
		return err
	}
	// Sin esto, el motor manda sus registros a Tailscale.
	envknob.SetNoLogsNoSupport()

	srv := &tsnet.Server{
		Dir:        c.dir,
		Hostname:   c.hostname,
		ControlURL: c.controlURL,
		UserLogf:   func(string, ...any) {},
	}
	defer srv.Close()
	report(event{State: stateStarting})
	client, err := srv.LocalClient()
	if err != nil {
		return err
	}

	if c.peer != "" {
		if err := waitRunning(ctx, client, report); err != nil {
			return err
		}
		return connectPeer(ctx, srv, c.peer, report)
	}

	listener, err := srv.Listen("tcp", fmt.Sprintf(":%d", c.servePort))
	if err != nil {
		return err
	}
	go func() {
		<-ctx.Done()
		listener.Close()
	}()
	go serve(listener, c.target)
	return watch(ctx, client, report, nil)
}

func waitRunning(ctx context.Context, client *local.Client, report func(event)) error {
	return watch(ctx, client, report, func(e event) bool { return e.State == stateRunning })
}

// watch informa de cada cambio de estado hasta que until devuelve true o se
// cancela ctx. Sigue mirando después de conectar porque la sesión caduca.
func watch(ctx context.Context, client *local.Client, report func(event), until func(event) bool) error {
	last := event{State: stateStarting}
	for {
		status, err := client.StatusWithoutPeers(ctx)
		if err != nil {
			return err
		}
		current := event{State: stateStarting}
		switch status.BackendState {
		case ipn.Running.String():
			if len(status.TailscaleIPs) > 0 {
				current = event{State: stateRunning, IP: status.TailscaleIPs[0].String()}
			}
		case ipn.NeedsMachineAuth.String():
			current.State = stateApproval
		case ipn.NeedsLogin.String():
			if status.AuthURL != "" {
				current = event{State: stateLogin, URL: status.AuthURL}
			}
		}
		if current != last {
			report(current)
			last = current
		}
		if until != nil && until(current) {
			return nil
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(pollInterval):
		}
	}
}

func serve(listener net.Listener, target string) {
	for {
		remote, err := listener.Accept()
		if err != nil {
			return
		}
		go func() {
			local, err := net.DialTimeout("tcp", target, dialTimeout)
			if err != nil {
				remote.Close()
				return
			}
			pipe(remote, local)
		}()
	}
}

// connectPeer no anuncia el puerto hasta tener al Mac al otro lado: así la app
// sabe si llega. Es esa misma conexión la que entrega, porque el Mac atiende a
// una sola tablet y cada conexión nueva echa a la anterior.
func connectPeer(ctx context.Context, srv *tsnet.Server, peer string, report func(event)) error {
	remote, err := dialPeer(ctx, srv, peer)
	if err != nil {
		return fmt.Errorf("el Mac no responde: %w", err)
	}
	defer remote.Close()

	listener, err := net.ListenTCP("tcp4", &net.TCPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		return err
	}
	defer listener.Close()
	listener.SetDeadline(time.Now().Add(acceptTimeout))
	report(event{State: stateConnected, Port: listener.Addr().(*net.TCPAddr).Port})
	local, err := listener.Accept()
	if err != nil {
		return err
	}
	listener.Close()

	stop := context.AfterFunc(ctx, func() {
		local.Close()
		remote.Close()
	})
	defer stop()
	pipe(remote, local)
	return nil
}

func dialPeer(ctx context.Context, srv *tsnet.Server, peer string) (net.Conn, error) {
	ctx, cancel := context.WithTimeout(ctx, peerTimeout)
	defer cancel()
	for {
		attempt, cancelAttempt := context.WithTimeout(ctx, dialTimeout)
		conn, err := srv.Dial(attempt, "tcp", peer)
		cancelAttempt()
		if err == nil {
			return conn, nil
		}
		select {
		case <-ctx.Done():
			return nil, err
		case <-time.After(pollInterval):
		}
	}
}

// pipe une las dos conexiones y vuelve cuando se cierra cualquiera de ellas.
func pipe(a, b net.Conn) {
	var once sync.Once
	closeBoth := func() {
		once.Do(func() {
			a.Close()
			b.Close()
		})
	}
	var wg sync.WaitGroup
	for _, ends := range [][2]net.Conn{{a, b}, {b, a}} {
		wg.Go(func() {
			io.Copy(ends[0], ends[1])
			closeBoth()
		})
	}
	wg.Wait()
}
