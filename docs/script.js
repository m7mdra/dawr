{
  const $ = id => document.getElementById(id);

  // The line in the hero. The first agent has the phone, and releasing it moves everybody up.
  const line = [["login tests", "Sign-in"], ["map screens", "Offline maps"], ["release check", "Install"], ["checkout", "Payment sheet"]];
  const NS = "http://www.w3.org/2000/svg";
  const add = (parent, tag, attributes, text) => {
    const node = document.createElementNS(NS, tag);
    for (const [name, value] of Object.entries(attributes)) node.setAttribute(name, value);
    if (text) node.textContent = text;
    return parent.appendChild(node);
  };
  const agents = line.map(([name, task]) => {
    const group = add($("tickets"), "g", { class: "ticket" });
    add(group, "path", { d: "M12 0H60A9 9 0 0 0 78 0H288A12 12 0 0 1 300 12V74A12 12 0 0 1 288 86H78A9 9 0 0 0 60 86H12A12 12 0 0 1 0 74V12A12 12 0 0 1 12 0Z" });
    add(group, "path", { class: "cut", d: "M69 18V70" });
    const pos = add(group, "text", { class: "pos", x: 34, y: 54 });
    add(group, "text", { class: "t-strong", x: 92, y: 38 }, name);
    add(group, "text", { class: "t-small", x: 92, y: 62 }, task);
    return { name, group, pos };
  });
  let lease = 7;
  const show = () => {
    agents.forEach(({ group, pos }, place) => {
      group.style.transform = `translateY(${19 + place * 102}px)`;
      group.classList.toggle("first", place === 0);
      pos.textContent = place + 1;
    });
    $("holder").textContent = agents[0].name;
    $("lease").textContent = lease;
    $("art-text").textContent = `${agents[0].name} has the Pixel 9. ${agents[1].name} is next.`;
  };
  show();
  $("next").addEventListener("click", () => { agents.push(agents.shift()); lease++; show(); });

  // The steps of a turn.
  const tabs = [...document.querySelectorAll("[role=tab]")];
  const open = tab => tabs.forEach(other => {
    const on = other === tab;
    other.setAttribute("aria-selected", on);
    other.tabIndex = on ? 0 : -1;
    $(other.getAttribute("aria-controls")).hidden = !on;
  });
  tabs.forEach((tab, at) => {
    tab.addEventListener("click", () => open(tab));
    tab.addEventListener("keydown", event => {
      const step = { ArrowDown: 1, ArrowRight: 1, ArrowUp: -1, ArrowLeft: -1 }[event.key];
      if (!step) return;
      event.preventDefault();
      const to = tabs[(at + step + tabs.length) % tabs.length];
      open(to);
      to.focus();
    });
  });

  // Answers of the real `dawr guard`. It says nothing when a command may run.
  const claim = (command, platform, hint = "") => `No lease for \`${command}\`. Run \`dawr claim ${platform}--owner "YOUR NAME" --purpose "YOUR TASK"\`, then \`dawr exec LEASE -- ${command}\`.${hint} Do not work around this.`;
  const answers = [
    ["adb install app.apk", claim("adb install app.apk", "--platform android ")],
    ["dawr exec 7-k3f9x2mq -- adb install app.apk", null, "It goes through a lease. Dawr checks the lease when it runs the command."],
    ["adb devices", null, "It only asks a question and changes nothing on a device."],
    ["./gradlew assembleDebug", null, "A plain build needs no device."],
    ["./gradlew connectedDebugAndroidTest", claim("./gradlew connectedDebugAndroidTest", "--platform android ")],
    ["maestro test login.yaml", claim("maestro test login.yaml", "", " Name the device there with `--device \"{device}\"` right after `maestro`.")],
    ["adb kill-server", "`adb kill-server` cuts off every other agent. Do not run it. Stop your own process by its id."],
  ];
  const buttons = answers.map(([command, blocked, reason]) => {
    const button = $("picks").appendChild(Object.assign(document.createElement("button"), { type: "button", textContent: command }));
    button.addEventListener("click", () => {
      buttons.forEach(other => other.setAttribute("aria-pressed", other === button));
      $("state").textContent = blocked ? "Blocked" : "Allowed";
      $("state").className = `state ${blocked ? "no" : "yes"}`;
      $("cmd").textContent = `$ ${command}`;
      $("why").textContent = blocked ?? reason;
    });
    button.setAttribute("aria-pressed", "false");
    return button;
  });
  buttons[0].setAttribute("aria-pressed", "true");

  document.querySelectorAll("[data-copy]").forEach(button => button.addEventListener("click", async () => {
    try {
      await navigator.clipboard.writeText($(button.dataset.copy).textContent);
      button.textContent = "Copied";
    } catch {
      getSelection().selectAllChildren($(button.dataset.copy));
      button.textContent = "Selected";
    }
    setTimeout(() => { button.textContent = "Copy"; }, 2000);
  }));
}
