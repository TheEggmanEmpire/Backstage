package com.eggman.backstage.linux

import com.eggman.backstage.data.FolderRule

/**
 * The guarded commands [FolderGuard] puts first in the PATH: one bash program under the names of the commands it stands
 * for. It checks the named files against the rules, moves what would be destroyed to the volume's Trash and leaves the
 * work itself to the real command. Folders are compared by identity as well as by name, so links, other mount points
 * and different case lead to the same rule.
 */
internal object FolderGuardCommands {
    const val READY = "backstage-guard-ready:"
    /** Not a command of its own: keeps the content of the named files, for the agent's file tools ([FolderGuard.keep]). */
    const val KEEP = "backstage-keep"
    private val commands = listOf(KEEP, "rm", "rmdir", "unlink", "shred", "truncate", "tee", "dd", "mv", "cp", "ln", "mkdir", "touch", "find")

    /** Stores [content] (base64 of [script]) in [folder] unless it is there unchanged, then prints [READY] and the PATH. */
    fun install(folder: String, hash: String, content: String): String {
        val present = commands.joinToString(" && ") { "[ \"$(readlink \"\$d/$it\")\" = guard ]" }
        return $$"""
            d=$$folder
            if [ "$(sha256sum 2>/dev/null < "$d/guard" | cut -c1-64)" != $$hash ] || ! { $$present; }; then
              t=$(mktemp -d $${LinuxShell.RUN}/new.XXXXXX) && printf %s '$$content' | base64 -d > "$t/guard" && chmod 700 "$t/guard" || exit 1
              for n in $${commands.joinToString(" ")}; do ln -s guard "$t/$n" || exit 1; done
              [ "$(sha256sum < "$t/guard" | cut -c1-64)" = $$hash ] || exit 1
              rm -rf "${d:?}"; mv "$t" "$d" || exit 1
              rm -rf "${d:?}/${t##*/}"
            fi
            printf '%s%s' '$$READY' "$PATH"
        """.trimIndent()
    }

    /** Prints the base64 of the absolute path of [path] with its links followed; its last parts need not exist. */
    fun resolve(path: String, follow: Boolean): String = "p=${LinuxShell.quote(path)}\nfollow=$follow\n" + $$"""
        case $p in /*) ;; *) p=$PWD/$p ;; esac
        last=
        if [ $follow = false ]; then
          case $p in */|*/.|*/..) ;; *) last=/${p##*/}; p=${p%/*}; p=${p:-/} ;; esac
        fi
        while case $p in ?*/) true ;; *) false ;; esac; do p=${p%/}; done
        n=0
        while [ ! -e "$p" ] && [ "$p" != / ]; do
          if [ -L "$p" ]; then
            n=$((n+1)); [ $n -le 40 ] || exit 1
            t=$(readlink -- "$p"; printf x); t=${t%?x}
            case $t in /*) p=$t ;; *) p=${p%/*}/$t ;; esac
          else
            last=/${p##*/}$last; p=${p%/*}; p=${p:-/}
          fi
        done
        r=$(readlink -f -- "$p"; printf x); r=${r%?x}
        [ -n "$r" ] || exit 1
        printf %s "$r$last" | base64 | tr -d '\n'
    """.trimIndent()

    fun script(rules: Map<String, FolderRule>, trash: Boolean): String = buildString {
        append("#!/usr/bin/env bash\n")
        fun array(name: String, values: List<String>) = append("$name=(").append(values.joinToString(" ", transform = LinuxShell::quote)).append(")\n")
        array("ROOTS", rules.keys.toList())
        array("RULES", rules.values.map { when (it) { FolderRule.FULL -> "full"; FolderRule.KEEP -> "keep"; FolderRule.READ_ONLY -> "ro" } })
        array("TRASHES", rules.keys.map(FolderPaths::trashFor))
        append("TRASH=${if (trash) 1 else 0}\nMAX_COPY=${PickedFolderGuard.MAX_COPY}\nKEEP_SECONDS=${FolderTrash.KEEP_MS / 1000}\n")
        append(BODY)
    }

    private val BODY = $$"""
shopt -s nullglob extglob lastpipe
unset CDPATH
name=${0##*/}
self=$(cd -P -- "${0%/*}" && pwd)
guarded=$PATH
clean=":$PATH:"
clean=${clean//":$self:"/:}
clean=${clean#:}; clean=${clean%:}
real=$(PATH=$clean type -P -- "$name") || [[ $name == $$KEEP ]] || { echo "$name: command not found" >&2; exit 127; }
PATH=$clean
rc=0; moved=0; expired=; SLOT=; at_from=

no() { printf '%s: %s: %s\n' "$name" "$1" "$2" >&2; rc=1; }
same() { [[ ${1,,} == "${2,,}" || $1 -ef $2 ]]; }

# at PATH [follow]: F = the absolute path with the links of its folder followed (with "follow" also its last part).
at() {
  local p=$1 d b rest= whole=
  F=
  [[ -n $p ]] || return
  while [[ $p == ?*/ ]]; do p=${p%/}; whole=1; done
  if [[ $p == */* ]]; then d=${p%/*}; b=${p##*/}; d=${d:-/}; else d=.; b=$p; fi
  if [[ -z $b || $b == . || $b == .. || ( -n $whole && -L $p ) ]]; then d=$p; b=; fi
  [[ $d == /* || $d == . ]] || d=./$d
  if [[ $d != "$at_from" ]]; then
    at_from=$d
    until at_to=$(cd -P -- "$d" 2>/dev/null && printf '%sx' "$PWD"); do
      rest=/${d##*/}$rest
      if [[ $d == */* ]]; then d=${d%/*}; d=${d:-/}; else break; fi
    done
    at_to=${at_to%x}; at_to=${at_to%/}$rest
  fi
  F=$at_to${b:+/$b}; F=${F:-/}
  if [[ -n $2 && -L $F ]]; then
    d=$(readlink -f -- "$F"; printf x); d=${d%?x}
    [[ -z $d ]] || F=$d
  fi
}

# classify F: K = "" (free), keep, ro or trash; I = the index of its rule; TOP = the protected folder F is or contains;
# HOME_PATH = F below the rule's own name of its folder, also when F came through another mount point or a link.
classify() {
  local q=$F i r
  HOME_PATH=$F
  K= I= TOP=
  [[ -n $F ]] || return
  case "${F,,}/" in */.backstage-trash/*) K=trash; return ;; esac
  while :; do
    for i in "${!ROOTS[@]}"; do
      # A link to a protected folder is not that folder: removing the link removes nothing in it.
      if [[ ${q,,} == "${ROOTS[i],,}" ]] || { [[ ! -L $q ]] && same "${q:-/}" "${ROOTS[i]}"; }; then
        I=$i; K=${RULES[i]}
        [[ ${q,,} == "${ROOTS[i],,}" ]] || HOME_PATH=${ROOTS[i]}${F#"$q"}
        [[ $K != full ]] || K=
        [[ -z $K || $q != "$F" ]] || TOP=${ROOTS[i]}
        break 2
      fi
    done
    [[ -n $q && $q != / ]] || break
    q=${q%/*}
  done
  [[ -z $TOP && -d $F && ! -L $F ]] || return
  for i in "${!ROOTS[@]}"; do
    [[ ${RULES[i]} != full ]] || continue
    r=${ROOTS[i]}
    while [[ -n $r ]]; do
      r=${r%/*}
      if same "${r:-/}" "$F"; then TOP=${ROOTS[i]}; K=${K:-keep}; return; fi
    done
  done
}

# stays NAME: true with a message when F must not go away.
stays() {
  if [[ $K == trash ]]; then no "$1" "the Trash is emptied only by the user"
  elif [[ $K == ro ]]; then no "$1" "read only (folder rule for ${ROOTS[I]})"
  elif [[ -n $TOP ]]; then no "$1" "protected against deleting (folder rule for $TOP)"
  elif [[ $K == keep && $TRASH != 1 ]]; then no "$1" "protected against deleting (folder rule for ${ROOTS[I]})"
  else return 1; fi
}
# fixed NAME: true with a message when F must not be changed.
fixed() { [[ $K == trash || $K == ro ]] && stays "$1"; }

# entry PATH: makes a Trash entry for it; SLOT = the folder for the item.
entry() {
  local t=${TRASHES[I]} now id p n
  SLOT=
  printf -v now '%(%s)T' -1
  mkdir -p -- "$t" || return 1
  if [[ $expired != *"|$t|"* ]]; then
    expired+="|$t|"
    for p in "$t"/*.path; do
      id=${p##*/}; id=${id%.path}
      [[ $id =~ ^([0-9]{10})-[0-9a-f]{8}$ ]] || continue
      (( now - 10#${BASH_REMATCH[1]} <= KEEP_SECONDS )) || rm -rf -- "${t:?}/${id:?}" "${t:?}/${id:?}.path"
    done
  fi
  for n in 1 2 3 4 5; do
    printf -v id '%010d-%04x%04x' "$now" $RANDOM $RANDOM
    if mkdir -- "$t/$id" 2>/dev/null; then
      SLOT=$t/$id
      printf %s "$1" > "$SLOT.path" && return 0
      return 1
    fi
  done
  return 1
}
drop() { [[ -z $SLOT ]] || { rm -f -- "${SLOT:?}.path"; rmdir -- "$SLOT" 2>/dev/null; }; }

# discard NAME: moves F to the Trash.
discard() {
  if entry "$HOME_PATH" && mv -- "$F" "$SLOT/"; then moved=$((moved+1)); return 0; fi
  drop
  no "$1" "could not be moved to the Trash and stays"
  return 1
}
# copy NAME: keeps the content of F, which is about to be emptied or replaced.
copy() {
  local size
  [[ -f $F && -s $F ]] || return 0
  if [[ $TRASH != 1 ]]; then no "$1" "its content is protected (folder rule for ${ROOTS[I]})"; return 1; fi
  size=$(wc -c < "$F") || { no "$1" "cannot be read, so its content cannot be kept"; return 1; }
  if (( size > MAX_COPY )); then no "$1" "too large to keep a copy of its content (folder rule for ${ROOTS[I]})"; return 1; fi
  if entry "$HOME_PATH" && cp -p -- "$F" "$SLOT/" && cmp -s -- "$F" "$SLOT/${F##*/}"; then moved=$((moved+1)); return 0; fi
  [[ -z $SLOT ]] || rm -f -- "${SLOT:?}/${F##*/}"
  drop
  no "$1" "its content could not be kept in the Trash"
  return 1
}

guard_rm() {
  local opts=() files=() plain=() end= rec= force= dir= ask= a i touched=
  for a; do
    if [[ -n $end ]]; then files+=("$a")
    elif [[ $a == -- ]]; then end=1
    elif [[ $a == --?* ]]; then
      opts+=("$a")
      case $a in
        --r*) rec=1 ;;
        --f*) force=1; ask= ;;
        --d*) dir=1 ;;
        --i*=n*) ask= ;;
        --i*=o*) ask=once ;;
        --i*) ask=always ;;
        --h*|--vers*) exec "$real" "$@" ;;
      esac
    elif [[ $a == -?* ]]; then
      opts+=("$a")
      [[ $a != *[rR]* ]] || rec=1
      [[ $a != *d* ]] || dir=1
      # The last of -f, -i and -I counts.
      for (( i = 1; i < ${#a}; i++ )); do
        case ${a:i:1} in f) force=1; ask= ;; i) force=; ask=always ;; I) force=; ask=once ;; esac
      done
    else files+=("$a"); fi
  done
  if [[ $ask == once && -z $rec ]] && (( ${#files[@]} <= 3 )); then ask=; fi
  if [[ -n $ask ]]; then
    for a in "${files[@]}"; do
      at "$a"; classify
      [[ -z $K ]] || { no "$a" "-i and -I cannot ask in a protected folder, so nothing was removed; without them it goes to the Trash"; return; }
    done
  fi
  for a in "${files[@]}"; do
    at "$a"; classify
    if [[ -z $K ]]; then plain+=("$a"); continue; fi
    touched=1
    if [[ ! -e $F && ! -L $F ]]; then [[ -n $force ]] || no "$a" "No such file or directory"
    elif stays "$a"; then :
    elif [[ $a =~ (^|/)\.\.?/*$ ]]; then no "$a" "refusing to remove this folder"
    elif [[ $a == */ && -L ${a%%+(/)} ]]; then no "$a" "Not a directory"
    elif [[ -d $F && ! -L $F && -z $rec ]]; then
      if [[ -n $dir ]]; then rmdir -- "$F" || rc=1; else no "$a" "Is a directory"; fi
    else discard "$a"; fi
  done
  [[ -n $touched ]] || exec "$real" "$@"
  if (( ${#plain[@]} )); then "$real" "${opts[@]}" -- "${plain[@]}" || rc=1; fi
}

guard_unlink() {
  local a end= files=()
  for a; do
    if [[ -n $end || $a != -?* ]]; then files+=("$a")
    elif [[ $a == -- ]]; then end=1
    else exec "$real" "$@"; fi
  done
  # It takes exactly one name; the real command explains anything else.
  (( ${#files[@]} == 1 )) || exec "$real" "$@"
  a=${files[0]}
  at "$a"; classify
  [[ -n $K ]] || exec "$real" "$@"
  if [[ ! -e $F && ! -L $F ]]; then no "$a" "No such file or directory"
  elif stays "$a"; then :
  elif [[ $a == */ ]]; then no "$a" "Not a directory"
  elif [[ -d $F && ! -L $F ]]; then no "$a" "Is a directory"
  else discard "$a"; fi
}

guard_rmdir() {
  local a end= parents=
  for a; do
    if [[ -z $end && $a == -- ]]; then end=1
    elif [[ -z $end && $a == -?* ]]; then
      if [[ $a == --p* || ( $a != --* && $a == *p* ) ]]; then parents=1; fi
    else
      at "$a"; classify
      if [[ -n $K ]] && ! stays "$a" && [[ -n $parents ]]; then no "$a" "in a protected folder; remove folders without -p"; fi
    fi
  done
  (( rc )) || exec "$real" "$@"
}

guard_shred() {
  local a
  for a; do
    at "$a" follow; classify
    [[ -z $K ]] || no "$a" "protected (folder rule)"
  done
  (( rc )) || exec "$real" "$@"
}

# Commands that empty the files they are given: truncate, tee, dd.
guard_contents() {
  local a end= skip= append= notrunc= files=()
  for a; do
    if [[ -n $skip ]]; then skip=
    elif [[ $name == dd ]]; then
      if [[ $a == of=* ]]; then files+=("${a#of=}"); fi
      if [[ $a == conv=*notrunc* ]]; then notrunc=1; fi
      if [[ $a == oflag=*append* ]]; then append=1; fi
    elif [[ -z $end && $a == -- ]]; then end=1
    elif [[ -z $end && $a == -?* ]]; then
      case $name:$a in
        truncate:--size|truncate:--reference|truncate:-*([co])[sr]) skip=1 ;;
        tee:--a*|tee:-+([!-a])a*|tee:-a*) append=1 ;;
      esac
    else files+=("$a"); fi
  done
  for a in "${files[@]}"; do at "$a" follow; classify; fixed "$a"; done
  (( rc )) && return
  # dd empties the file before it appends, and without emptying it still writes over the beginning: only both keep it all.
  [[ $name != dd || -n $notrunc ]] || append=
  if [[ -z $append ]]; then
    for a in "${files[@]}"; do
      at "$a" follow; classify
      [[ $K != keep ]] || copy "$a" || return
    done
  fi
  (( moved )) || exec "$real" "$@"
  "$real" "$@" || rc=1
}

# merge FROM TO: cp puts the content of folder FROM into the existing folder TO. Adds the files it replaces to "losing".
merge() {
  local from=${1%/} to=$2 x d how=
  from=${from:-/.}
  [[ $from == /* ]] || from=./$from
  [[ -z $links ]] || how=-L
  find $how "$from/" -mindepth 1 -print0 2>/dev/null | while IFS= read -r -d '' x; do
    d=${to%/}/${x#"$from/"}
    at "$d" follow; classify
    [[ -n $K ]] || continue
    [[ ! -d $x || ! -d $F ]] || continue
    [[ -z $noclobber || ! -e $F ]] || continue
    if fixed "$d"; then return; fi
    [[ $K == keep && -s $F && -f $F && ! -d $x && -z $noclobber && -z $backup && ! $x -ef $F ]] || continue
    [[ -z $update || $x -nt $F ]] || continue
    if [[ ! -L $x ]] && cmp -s -- "$x" "$F"; then continue; fi
    if [[ $TRASH != 1 ]]; then no "$d" "would be replaced (folder rule for ${ROOTS[I]})"; return; fi
    losing+=("$d")
  done
}

# mv, cp, ln: what they replace or take away matters; reading from a protected folder is fine.
guard_transfer() {
  local a b end= skip= into= whole= noclobber= force= backup= update= rec= links= parents= files=() finals=() losing=() i source_rule
  for a; do
    case $skip in into) into=$a; skip=; continue ;; other) skip=; continue ;; esac
    if [[ -n $end || $a != -?* ]]; then files+=("$a"); continue; fi
    case $a in
      --) end=1 ;;
      --t*=*) into=${a#*=} ;;
      --t*) skip=into ;;
      --suffix) skip=other ;;
      --no-t*) whole=1 ;;
      --no-cl*) noclobber=1 ;;
      --backup=none|--backup=off) ;;
      --b*) backup=1 ;;
      --update|--update=older) update=1 ;;
      --f*|--i*) force=1 ;;
      --rec*|--ar*) rec=1 ;;
      --de*) links=1 ;;
      --pa*) parents=1 ;;
      --*) ;;
      *)
        if [[ $a =~ ^-([a-su-zA-RT-Z]*)t(.*)$ ]]; then
          if [[ -n ${BASH_REMATCH[2]} ]]; then into=${BASH_REMATCH[2]}; else skip=into; fi
          a=-${BASH_REMATCH[1]}
        elif [[ $a =~ ^-([a-zA-RT-Z]*)S(.*)$ ]]; then
          [[ -n ${BASH_REMATCH[2]} ]] || skip=other
          a=-${BASH_REMATCH[1]}
        fi
        [[ $a != *T* ]] || whole=1
        [[ $a != *[raR]* ]] || rec=1
        [[ $a != *L* ]] || links=1
        [[ $a != *n* ]] || noclobber=1
        [[ $a != *b* ]] || backup=1
        [[ $a != *[fi]* ]] || force=1
        [[ $a != *u* ]] || update=1 ;;
    esac
  done
  # The last of mv's -n, -f and -i counts; with a mix the file is taken as replaced.
  if [[ $name == ln || ( $name == mv && -n $force ) ]]; then noclobber=; fi
  if [[ -z $into ]]; then
    if (( ${#files[@]} < 2 )); then
      if [[ $name != ln || ${#files[@]} == 0 ]]; then exec "$real" "$@"; fi
      into=.
    else
      b=${files[-1]}; unset 'files[-1]'
      if [[ -z $whole && -d $b ]]; then into=$b; else finals=("$b"); fi
    fi
  fi
  if [[ -n $into ]]; then
    for a in "${files[@]}"; do
      while [[ $a == ?*/ ]]; do a=${a%/}; done
      [[ $name == cp && -n $parents ]] || a=${a##*/}
      if [[ $a == . || $a == .. ]]; then a=; fi
      finals+=("${into%/}/$a")
    done
  fi
  for i in "${!files[@]}"; do
    source_rule=
    if [[ $name == mv ]]; then
      at "${files[i]}"; classify
      if [[ $K == trash || $K == ro || -n $TOP ]]; then stays "${files[i]}"; continue; fi
      [[ $K != keep ]] || source_rule=$I
    fi
    a=${finals[i]:-${finals[0]}}
    if [[ $name == cp ]]; then at "$a" follow; else at "$a"; fi
    classify
    fixed "$a" && continue
    if [[ $name == cp && -n $rec && -d ${files[i]} && -d $F ]]; then
      [[ -z $K && -z $TOP ]] || merge "${files[i]}" "$F"
      continue
    fi
    if [[ -n $source_rule && $I != "$source_rule" ]]; then
      no "${files[i]}" "must stay in ${ROOTS[source_rule]} (folder rule: no deleting); copy it with cp"
      continue
    fi
    [[ $K == keep && -z $noclobber && -z $backup && -f $F ]] || continue
    [[ ! ${files[i]} -ef $F ]] || continue
    [[ -z $update || ${files[i]} -nt $F ]] || continue
    if [[ $name == ln ]]; then
      [[ -z $force ]] || no "$a" "would be replaced (folder rule for ${ROOTS[I]})"
      continue
    fi
    if [[ $TRASH != 1 && -s $F ]]; then no "$a" "would be replaced (folder rule for ${ROOTS[I]})"; continue; fi
    losing+=("$a")
  done
  (( rc )) && return
  (( ${#losing[@]} )) || exec "$real" "$@"
  for a in "${losing[@]}"; do
    if [[ $name == cp ]]; then at "$a" follow; else at "$a"; fi
    classify
    copy "$a" || return
  done
  "$real" "$@" || rc=1
}

guard_create() {
  local a end=
  for a; do
    if [[ -z $end && $a == -- ]]; then end=1; continue; fi
    if [[ -z $end && $a == -?* ]]; then continue; fi
    at "$a" follow; classify; fixed "$a"
  done
  (( rc )) || exec "$real" "$@"
}

# find runs the commands of -exec through the guarded PATH; -delete becomes the guarded rm where a rule may apply.
guard_find() {
  local a start=() changed=() links= inside= deletes= first=1 skip= paths=
  for a; do
    case $a in -delete) deletes=1 ;; -follow) links=1 ;; esac
  done
  PATH=$guarded
  [[ -n $deletes ]] || exec "$real" "$@"
  for a; do
    if [[ -n $first ]]; then
      if [[ -n $skip ]]; then skip=; start+=("$a"); continue; fi
      case $a in
        -H|-P|-O*) start+=("$a"); continue ;;
        -L) links=1; start+=("$a"); continue ;;
        -D) skip=1; start+=("$a"); continue ;;
        -*|'('|'!'|')'|,) first= ;;
        *) paths=1; start+=("$a"); at "$a" follow; classify; [[ -z $K ]] || inside=1; continue ;;
      esac
    fi
    if [[ $a == -delete ]]; then changed+=(-exec "$self/rm" -d -- '{}' ';'); else changed+=("$a"); fi
  done
  if [[ -z $paths ]]; then at . follow; classify; [[ -z $K ]] || inside=1; fi
  [[ -n $inside || -n $links ]] || exec "$real" "$@"
  exec "$real" "${start[@]}" -depth "${changed[@]}"
}

case $name in
  $$KEEP) for a; do at "$a" follow; classify; fixed "$a" || [[ $K != keep ]] || copy "$a"; done ;;
  rm) guard_rm "$@" ;;
  unlink) guard_unlink "$@" ;;
  rmdir) guard_rmdir "$@" ;;
  shred) guard_shred "$@" ;;
  truncate|tee|dd) guard_contents "$@" ;;
  mv|cp|ln) guard_transfer "$@" ;;
  mkdir|touch) guard_create "$@" ;;
  find) guard_find "$@" ;;
  *) exec "$real" "$@" ;;
esac
(( moved == 0 )) || echo "$name: $moved item(s) kept in the Backstage Trash" >&2
exit $rc
""".trimStart('\n')
}
