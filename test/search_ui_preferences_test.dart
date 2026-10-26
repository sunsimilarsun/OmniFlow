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
 test('scope booleans are not permissions',(){
   final p=SearchUiPreferences.fromWire(const SearchUiPreferences(contacts:false).toWire());
   expect(p.contacts,isFalse);expect(p.apps,isTrue);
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
