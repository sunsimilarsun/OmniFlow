import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:omniflow/src/services/search_ui_preferences.dart';

class _Memory implements SearchUiTransport {
  SearchUiPreferences value=const SearchUiPreferences();
  int writes=0;bool fail=false;
  @override Future<SearchUiPreferences> read()async=>value;
  @override Future<SearchUiPreferences> write(SearchUiPreferences next)async{
    if(fail)throw StateError('simulated storage failure');writes++;value=next;return value;
  }
}
void main(){
 test('native wire shape roundtrip',(){
   const p=SearchUiPreferences(theme:OmniThemePreference.dark,defaultRuleId:'google',contacts:false,sourceIcons:{'google':'globe'});
   expect(SearchUiPreferences.fromWire(p.toWire()).toWire(),p.toWire());
 });
 test('invalid schema rejected',()=>expect(()=>SearchUiPreferences.fromWire({'schemaVersion':2}),throwsFormatException));
 test('wrong field type rejected',(){
   final m=const SearchUiPreferences().toWire()..['scopes']='all';
   expect(()=>SearchUiPreferences.fromWire(m),throwsFormatException);
 });
 test('invalid icon rejected',(){
   final m=const SearchUiPreferences().toWire()..['sourceIcons']={'x':'remote'};
   expect(()=>SearchUiPreferences.fromWire(m),throwsFormatException);
 });
 test('schema one accepts bounded local app and icon pack choices', () {
   const icons = {'old': 'globe', 'app': 'app:com.example.app',
     'auto': 'pack:com.example.icons', 'selected': 'pack:com.example.icons:browser_icon'};
   const value = SearchUiPreferences(sourceIcons: icons);
   expect(SearchUiPreferences.fromWire(value.toWire()).sourceIcons, icons);
   expect(value.toWire()['schemaVersion'], 1);
 });
 test('icon references cannot encode paths URLs or malformed package names', () {
   for (final icon in ['app:', 'app:com.example/app', 'pack:com.example:../icon',
     'pack:com.example:@drawable/icon', 'pack:com.example:icon:extra',
     'app:com.example:icon', 'app:com.example\n', 'https://remote.invalid/icon',
     'pack:com.example:${'a' * 129}']) {
     final raw = const SearchUiPreferences().toWire()..['sourceIcons'] = {'x': icon};
     expect(() => SearchUiPreferences.fromWire(raw), throwsFormatException, reason: icon);
   }
 });
 test('scope booleans are not permissions',(){
   final p=SearchUiPreferences.fromWire(const SearchUiPreferences(contacts:false).toWire());
   expect(p.contacts,isFalse);expect(p.apps,isTrue);
 });
 test('separate R3 source switches and legacy scopes migrate without reset',(){
   final old = <String,Object?>{'schemaVersion':1,'theme':'auto','defaultRuleId':null,
     'scopes':<String,bool>{'apps':true,'contacts':false,'calendar':true},
     'sourceIcons':<String,String>{}};
   final loaded = SearchUiPreferences.fromWire(old);
   expect(loaded.content,isTrue);expect(loaded.memos,isTrue);expect(loaded.todos,isTrue);
   final edited = loaded.copyWith(content:false,memos:false,todos:false);
   final scopes = edited.toWire()['scopes'] as Map<String,Object?>;
   expect(scopes['content'],isFalse);expect(scopes['memos'],isFalse);
   expect(scopes['todos'],isFalse);expect(scopes['contacts'],isFalse);
   expect(SearchUiPreferences.fromWire(edited.toWire()).content,isFalse);
   final invalid = edited.toWire()..['scopes'] = {...scopes,'todos':'sometimes'};
   expect(()=>SearchUiPreferences.fromWire(invalid),throwsFormatException);
 });
 test('source label display preference survives roundtrip and legacy upgrade', () {
    const hidden = SearchUiPreferences(showSourceLabels: false);
    expect(SearchUiPreferences.fromWire(hidden.toWire()).showSourceLabels, isFalse);
    final legacy = hidden.toWire()..remove('showSourceLabels');
    expect(SearchUiPreferences.fromWire(legacy).showSourceLabels, isTrue);
    final invalid = hidden.toWire()..['showSourceLabels'] = 'false';
    expect(() => SearchUiPreferences.fromWire(invalid), throwsFormatException);
  });
 test('failed source label preference write never claims display change', () async {
    final transport = _Memory()..fail = true;
    final appearance = SearchAppearance(transport: transport);
    await expectLater(
      appearance.update((p) => p.copyWith(showSourceLabels: false)),
      throwsStateError,
    );
    expect(appearance.value.showSourceLabels, isTrue);
    appearance.dispose();
  });
 test('three theme modes map explicitly',(){
   expect(OmniThemePreference.values.map((x)=>x.mode),[ThemeMode.light,ThemeMode.system,ThemeMode.dark]);
 });
 test('read does not write',()async{
   final store=_Memory(),state=SearchAppearance(transport:_Memory());
   final current=SearchAppearance(transport:store);await current.load();expect(store.writes,0);
   current.dispose();state.dispose();
 });
 test('queued preference updates use most recent snapshot',()async{
   final store=_Memory(),state=SearchAppearance(transport:_Memory());state.dispose();
   final current=SearchAppearance(transport:store);
   await Future.wait([current.update((p)=>p.copyWith(contacts:false)),current.update((p)=>p.copyWith(theme:OmniThemePreference.dark))]);
   expect(current.value.contacts,isFalse);expect(current.value.theme,OmniThemePreference.dark);expect(store.writes,2);current.dispose();
 });
 test('failed write does not publish fabricated success',()async{
   final store=_Memory()..fail=true;final state=SearchAppearance(transport:store);
   await expectLater(state.update((p)=>p.copyWith(defaultRuleId:'x')),throwsStateError);
   expect(state.value.defaultRuleId,isNull);state.dispose();
 });
 test('queue can recover after a failure',()async{
   final store=_Memory()..fail=true;final state=SearchAppearance(transport:store);
   await expectLater(state.update((p)=>p.copyWith(contacts:false)),throwsStateError);
   store.fail=false;await state.update((p)=>p.copyWith(calendar:false));expect(state.value.calendar,isFalse);state.dispose();
 });
}
