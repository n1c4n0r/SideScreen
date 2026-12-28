//go:build android

package main

// Android no deja que las apps consulten las interfaces de red ni el DNS del
// modo habitual. Este módulo de Tailscale pone los sustitutos.
import _ "tailscale.com/feature/androidbin"
