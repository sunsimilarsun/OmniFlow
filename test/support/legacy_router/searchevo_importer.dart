import 'dart:convert';
import 'dart:typed_data';
import 'package:archive/archive.dart';
import 'package:omniflow/src/models/route_rule.dart';

class SearchEvoCandidate {
  const SearchEvoCandidate({required this.index,required this.name,required this.rule,
    required this.warnings,required this.defaultSelected});
  final int index;
  final String name;
  final RouteRule? rule;
  final List<String> warnings;
  final bool defaultSelected;
}

class SearchEvoImporter {
  const SearchEvoImporter();
  static const maxZipBytes=8*1024*1024;
  static const maxInfoBytes=2*1024*1024;

  List<SearchEvoCandidate> decodeZip(Uint8List bytes) {
    if (bytes.length > maxZipBytes) throw const FormatException('备份文件超过 8 MB');
    final archive=ZipDecoder().decodeBytes(bytes,verify:true);
    final info=archive.findFile('info.json');
    if (info == null || !info.isFile || info.size > maxInfoBytes) {
      throw const FormatException('不是有效的 SearchEvo 备份：info.json 缺失或过大');
    }
    final data=info.readBytes();
    if(data==null)throw const FormatException('ZIP 中的 info.json 无法读取');
    return decodeInfoJson(utf8.decode(data));
  }

  List<SearchEvoCandidate> decodeInfoJson(String raw) {
    if (raw.length > maxInfoBytes) throw const FormatException('info.json 过大');
    final data=jsonDecode(raw);
    if (data is! Map || data['search'] is! List || data['version'] is! num) {
      throw const FormatException('不支持的 SearchEvo info.json 结构');
    }
    final searches=data['search'] as List;
    if (searches.length > 200) throw const FormatException('搜索规则超过 200 条');
    final seen=<String>{};
    final output=<SearchEvoCandidate>[];
    for (var i=0;i<searches.length;i++) {
      final src=searches[i];
      if (src is! Map) {
        output.add(SearchEvoCandidate(index:i,name:'第 ${i+1} 条',rule:null,
          warnings:const ['规则结构不正确'],defaultSelected:false));
        continue;
      }
      final name=(src['name'] as String? ?? '').trim();
      final template=(src['url'] as String? ?? '').trim()
          .replaceAll('%s','{query}').replaceAll('%q','{query}');
      final pkg=(src['pkgName'] as String? ?? '').trim();
      final cls=(src['targetClass'] as String? ?? '').trim();
      final extern=(src['externUrl'] as String? ?? '').trim();
      final alias=(src['tag'] as String? ?? '').trim();
      final messages=<String>[];
      final type=template.isEmpty && cls.isNotEmpty
          ? RouteActionType.activity : RouteActionType.url;
      if (type == RouteActionType.activity) messages.add('仅启动指定 Activity，不会向其传入搜索词');
      if (extern.isNotEmpty) messages.add('原规则含额外 Intent；v0.2 不执行该字段，请人工核对');
      if (template.isEmpty && cls.isEmpty) messages.add('既无搜索 URL 也无 Activity，暂不可导入');
      final mode=pkg.isNotEmpty ? OpenMode.specifiedApp : OpenMode.system;
      final rule=RouteRule(
        id:'searchevo_${i+1}',name:name,alias:alias,urlTemplate:template,
        mode:mode,actionType:type,
        packageName:pkg.isEmpty ? null : pkg,
        targetClass:cls.isEmpty ? null : cls,
        iconKey:'search',
      );
      final validation=RouteRule.validationError(rule);
      if (validation != null) messages.add(validation);
      final signature='$template\u0000$pkg\u0000$cls\u0000$extern';
      if (!seen.add(signature)) messages.add('与备份前面的规则重复，默认不导入');
      // An activity or external Intent needs explicit review even when valid.
      final safeToSelect=validation == null &&
          !messages.any((m)=>m.contains('重复')) &&
          type == RouteActionType.url && extern.isEmpty;
      output.add(SearchEvoCandidate(index:i,name:name.isEmpty?'第 ${i+1} 条':name,
        rule:validation == null ? rule : null,
        warnings:messages,defaultSelected:safeToSelect));
    }
    return output;
  }

  static String signature(RouteRule rule) =>
      '${rule.actionType.name}\u0000${rule.urlTemplate}\u0000${rule.packageName ?? ''}\u0000${rule.targetClass ?? ''}';

  static List<RouteRule> merge(List<RouteRule> existing,
      List<SearchEvoCandidate> candidates, Set<int> selectedIndices) {
    final merged=List<RouteRule>.of(existing);
    final signatures=existing.map(signature).toSet();
    final ids=existing.map((r)=>r.id).toSet();
    final aliases=existing.where((r)=>r.alias.isNotEmpty).map((r)=>r.alias.toLowerCase()).toSet();
    for (final c in candidates) {
      if (!selectedIndices.contains(c.index) || c.rule == null) continue;
      final r=c.rule!;
      if (!signatures.add(signature(r))) continue;
      var id=r.id;
      for(var n=1;ids.contains(id);n++){id='${r.id}_$n';}
      ids.add(id);
      final alias=r.alias.isNotEmpty && !aliases.add(r.alias.toLowerCase()) ? '' : r.alias;
      merged.add(r.copyWith(id:id,alias:alias));
    }
    return merged;
  }
}
