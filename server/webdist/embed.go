package webdist

import (
	"embed"
	"io/fs"
)

//go:embed all:dist
var embeddedFS embed.FS

// DistFS returns the embedded web portal filesystem rooted at dist/.
func DistFS() (fs.FS, error) {
	return fs.Sub(embeddedFS, "dist")
}
