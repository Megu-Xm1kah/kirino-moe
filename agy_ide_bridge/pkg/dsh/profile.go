package dsh

import (
	"bytes"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
)

// AntiGem's own dsh profile, $DSH_HOME/profiles/antigem (chats live outside profiles, in $DSH_HOME/sessions). A dsh
// profile is a small npm project: package.json's dsh.profile.bundles lists the bundles whose patch layers compose dsh,
// its dependencies are the plugins installed into it (with pnpm), cordis.patch.yml is the profile's own layer (dsh's
// plugin manager writes plugin on/off states there). The bridge owns the first bundles of the list:
//
//	@deepseek-ai/dsh-base      the harness itself
//	@deepseek-ai/dsh-web-app   the browser UI, only while browser access is on (same process: same chats, no second
//	                           writer of a chat on Android, where the chat file lock is off)
//	@deepseek-ai/dsh-sdk-app   the SDK app the bridge talks to over stdin/stdout (last: its rows win)
//
// and leaves every other bundle (plugins) where it is, after them.

const profileName = "antigem"

const (
	bundleBase = "@deepseek-ai/dsh-base"
	bundleWeb  = "@deepseek-ai/dsh-web-app"
	bundleSDK  = "@deepseek-ai/dsh-sdk-app"
)

// webLinkPackage is the small plugin that opens a chat in the browser UI from the link the app opens.
const webLinkPackage = "antigem-dsh-web"

func (m *Manager) profileDir() string { return filepath.Join(m.dshHome(), "profiles", profileName) }

// desiredBundles is the bundle list the bridge wants: its own first, the user's plugins after them as they were.
func desiredBundles(current []string, web bool) []string {
	out := []string{bundleBase}
	if web {
		out = append(out, bundleWeb)
	}
	out = append(out, bundleSDK)
	seen := map[string]bool{bundleBase: true, bundleWeb: true, bundleSDK: true}
	for _, b := range current {
		if !seen[b] {
			seen[b] = true
			out = append(out, b)
		}
	}
	return out
}

// readManifest reads the profile's package.json as a generic object (fields the bridge does not own are kept), and its
// bundle list; nil when it does not exist or is not JSON.
func readManifest(dir string) (map[string]interface{}, []string) {
	b, err := os.ReadFile(filepath.Join(dir, "package.json"))
	if err != nil {
		return nil, nil
	}
	var doc map[string]interface{}
	if json.Unmarshal(b, &doc) != nil {
		return nil, nil
	}
	var bundles []string
	if d, _ := doc["dsh"].(map[string]interface{}); d != nil {
		if p, _ := d["profile"].(map[string]interface{}); p != nil {
			list, _ := p["bundles"].([]interface{})
			for _, x := range list {
				if s, ok := x.(string); ok && s != "" {
					bundles = append(bundles, s)
				}
			}
		}
	}
	return doc, bundles
}

// manifestFor is the profile's package.json with the bridge's bundles in place.
func manifestFor(doc map[string]interface{}, current []string, web bool) map[string]interface{} {
	if doc == nil {
		doc = map[string]interface{}{"name": "dsh-profile-" + profileName, "private": true, "dependencies": map[string]interface{}{}}
	}
	d, _ := doc["dsh"].(map[string]interface{})
	if d == nil {
		d = map[string]interface{}{}
		doc["dsh"] = d
	}
	p, _ := d["profile"].(map[string]interface{})
	if p == nil {
		p = map[string]interface{}{}
		d["profile"] = p
	}
	p["bundles"] = desiredBundles(current, web)
	return doc
}

const profileWorkspaceYAML = "packages:\n  - .\n\nnodeLinker: hoisted\nautoInstallPeers: false\n"

const profileRootYAML = "# dsh profile root — an empty entry list. The tree is composed as patches: each bundle in package.json's\n" +
	"# dsh.profile.bundles, then cordis.patch.yml, then the --patch overlays (AntiGem's bridge adds one on every start).\n[]\n"

const profileUserYAML = "# AntiGem's dsh profile: your own patch layer (dsh's plugin manager also records plugin on/off states here).\n[]\n"

// ensureProfile writes the profile before a dsh start: the missing files, the bridge's bundles in package.json, and,
// with browser access on, the chat-link plugin.
func (m *Manager) ensureProfile(cfg Config) error {
	dir := m.profileDir()
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return err
	}
	doc, current := readManifest(dir)
	b, err := json.MarshalIndent(manifestFor(doc, current, cfg.Web), "", "  ")
	if err != nil {
		return err
	}
	if err := writeIfChanged(filepath.Join(dir, "package.json"), append(b, '\n'), 0o600); err != nil {
		return err
	}
	for name, content := range map[string]string{"pnpm-workspace.yaml": profileWorkspaceYAML, "cordis.yml": profileRootYAML, "cordis.patch.yml": profileUserYAML} {
		if _, err := os.Stat(filepath.Join(dir, name)); os.IsNotExist(err) {
			if err := writeFileAtomic(filepath.Join(dir, name), []byte(content), 0o600); err != nil {
				return err
			}
		}
	}
	if cfg.Web {
		pkg := filepath.Join(dir, "node_modules", webLinkPackage)
		for name, content := range map[string]string{"package.json": webLinkManifest, "index.js": webLinkServerJS, "client.js": webLinkClientJS} {
			if err := writeIfChanged(filepath.Join(pkg, name), []byte(content), 0o644); err != nil {
				return err
			}
		}
	}
	return nil
}

// profileState is what a dsh start reads from the profile (bundles, plugin dependencies, the profile's own layer), for
// the restart fingerprint: a plugin installed, removed or switched restarts dsh on its next idle use.
func (m *Manager) profileState(cfg Config) string {
	dir := m.profileDir()
	doc, current := readManifest(dir)
	var deps interface{}
	if doc != nil {
		deps = doc["dependencies"]
	}
	user, _ := os.ReadFile(filepath.Join(dir, "cordis.patch.yml"))
	return jsonText([]interface{}{desiredBundles(current, cfg.Web), deps}) + "\x00" + string(user)
}

func writeIfChanged(path string, data []byte, perm os.FileMode) error {
	if cur, err := os.ReadFile(path); err == nil && bytes.Equal(cur, data) {
		return nil
	}
	return writeFileAtomic(path, data, perm)
}

// --- the chat-link plugin ------------------------------------------------------------------------

// The app opens dsh's browser UI with #antigem-session=<id> after the login link; this plugin's browser half opens that
// chat (dsh's UI keeps the open chat in memory only, and has no address for it). Its node half does nothing.
const webLinkManifest = `{
  "name": "antigem-dsh-web",
  "version": "1.0.0",
  "private": true,
  "description": "Written by AntiGem's bridge: opens the chat named in the link the app opens",
  "type": "module",
  "exports": {
    ".": "./index.js",
    "./client": "./client.js",
    "./package.json": "./package.json"
  },
  "dsh": {
    "client": {
      "inject": ["@deepseek-ai/dsh-client-ui-workspace"],
      "platform": "web"
    }
  }
}
`

const webLinkServerJS = `// Written by AntiGem's bridge: the node half of the chat-link plugin (the browser half is client.js).
export const name = "antigem-dsh-web";
export function apply() {}
`

const webLinkClientJS = `window.__ModuleLoader__.load({id:"antigem-dsh-web",factory:require=>{var module={exports:{}};var exports=module.exports;
// Written by AntiGem's bridge: open the chat the link names (#antigem-session=<id>). The UI restores the chat it showed
// last (its saved selection) once its lists load: the selection is set to this chat first, so that restore opens it;
// when the restore already ran, the chat is opened directly once the list knows it.
const inject=["uiWorkspace","sessions"];
function apply(ctx){
  const m=/(?:^#|[#&])antigem-session=([^&]+)/.exec(location.hash||"");
  if(!m)return;
  const id=decodeURIComponent(m[1]);
  try{history.replaceState(null,"",location.pathname+location.search)}catch(e){}
  const ws=ctx.uiWorkspace;
  try{if(ws.mainReference===void 0&&ws.selection&&typeof ws.selection.set==="function")ws.selection.set({sessionId:id})}catch(e){}
  let done=false,stop,poll,quit;
  const finish=()=>{done=true;if(stop){try{stop()}catch(e){}stop=void 0}clearInterval(poll);clearTimeout(quit)};
  const known=()=>{try{const s=ctx.sessions.list.getSnapshot();return !!(s&&s.byId&&s.byId[id])}catch(e){return false}};
  const shown=()=>{try{return ws.mainReference&&ws.mainReference.sessionId}catch(e){return void 0}};
  const check=()=>{
    if(done||!known())return;
    if(shown()===id)return finish();
    if(ws.mainReference===void 0)return; // the restore opens it
    finish();
    try{ws.openSession(id)}catch(e){console.warn("antigem-dsh-web: could not open "+id,e)}
  };
  try{stop=ctx.sessions.list.subscribe(check)}catch(e){}
  poll=setInterval(check,300);
  quit=setTimeout(()=>{if(!done){finish();console.warn("antigem-dsh-web: chat "+id+" did not open")}},30000);
  check();
}
exports.apply=apply;exports.inject=inject;return module.exports}});
`

// webLinkRow is the patch row loading the chat-link plugin (with browser access on).
func webLinkRow() string {
	return "    - id: antigem-web-link\n      name: '" + webLinkPackage + "'\n"
}

func isManagedBundle(name string) bool {
	return name == bundleBase || name == bundleWeb || name == bundleSDK || strings.HasPrefix(name, webLinkPackage)
}
