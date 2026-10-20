import 'dart:typed_data';
import 'package:file_picker/file_picker.dart';
import 'package:flutter/material.dart';
import '../import/searchevo_importer.dart';
import '../models/route_rule.dart';
import '../services/route_repository.dart';

class SearchEvoImportPage extends StatefulWidget {
  const SearchEvoImportPage({super.key,required this.existingRules});
  final List<RouteRule> existingRules;
  @override
  State<SearchEvoImportPage> createState()=>_SearchEvoImportPageState();
}

class _SearchEvoImportPageState extends State<SearchEvoImportPage> {
  final importer=const SearchEvoImporter();
  List<SearchEvoCandidate> candidates=[];
  Set<int> selected={};
  String? error;
  bool busy=false;

  Future<void> pickBackup() async {
    if(busy)return;
    setState(()=>busy=true);
    try {
      final file=await FilePicker.platform.pickFiles(
        type:FileType.custom,allowedExtensions:['zip'],withData:true);
      if(file==null)return;
      final chosen=file.files.single;
      if(chosen.size>SearchEvoImporter.maxZipBytes){throw const FormatException('文件超过 8MB');}
      final Uint8List? bytes=chosen.bytes;
      if(bytes==null)throw const FormatException('无法读取 ZIP 文件');
      final list=importer.decodeZip(bytes);
      if(mounted)setState(() {
        candidates=list;
        selected={for(final c in list) if(c.defaultSelected) c.index};
        error=null;
      });
    }catch(e){if(mounted)setState(()=>error='解析失败：$e');}
    finally{if(mounted)setState(()=>busy=false);}
  }

  Future<void> saveSelected() async {
    final merged=SearchEvoImporter.merge(widget.existingRules,candidates,selected);
    final newCount=merged.length-widget.existingRules.length;
    if(newCount==0){
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content:Text('没有可新增的规则：可能已存在或未勾选')));
      return;
    }
    final yes=await showDialog<bool>(context:context,builder:(ctx)=>AlertDialog(
      title:const Text('确认导入到 OmniFlow？'),
      content:Text('将新增 $newCount 条规则，不删除现有配置。规则中的指定 App 和 Activity 不会在导入时自动执行。'),
      actions:[TextButton(onPressed:()=>Navigator.pop(ctx,false),child:const Text('取消')),
        FilledButton(onPressed:()=>Navigator.pop(ctx,true),child:const Text('确认导入'))],
    ));
    if(yes!=true||!mounted)return;
    setState(()=>busy=true);
    try {
      await RouteRepository().save(merged);
      if(mounted)Navigator.pop(context,merged);
    }catch(e){
      if(mounted)ScaffoldMessenger.of(context).showSnackBar(SnackBar(content:Text('保存失败：$e')));
    }finally{if(mounted)setState(()=>busy=false);}
  }

  @override
  Widget build(BuildContext context){
    final valid=candidates.where((c)=>c.rule!=null).length;
    return Scaffold(
      appBar:AppBar(title:const Text('导入 SearchEvo 搜索配置')),
      body:Column(children:[
        Padding(padding:const EdgeInsets.all(16),child:Column(crossAxisAlignment:CrossAxisAlignment.stretch,children:[
          const Text('仅读取所选 ZIP 的 info.json 中 search 列表；联系人、已装应用记录、快捷动作及其他信息不会导入，也不会上传。'),
          const SizedBox(height:12),
          FilledButton.icon(onPressed:busy?null:pickBackup,icon:const Icon(Icons.folder_open),label:const Text('选择 SearchEvo 备份 ZIP')),
          if(error!=null)Padding(padding:const EdgeInsets.only(top:8),child:Text(error!,style:TextStyle(color:Theme.of(context).colorScheme.error))),
          if(candidates.isNotEmpty)Padding(padding:const EdgeInsets.only(top:8),child:Text(
            '共 ${candidates.length} 条 · 可导入 $valid 条 · 当前选择 ${selected.length} 条',
            style:Theme.of(context).textTheme.titleSmall)),
        ])),
        Expanded(child:candidates.isEmpty?const Center(child:Text('选择备份文件后预览各条规则')):
          ListView.builder(itemCount:candidates.length,itemBuilder:(ctx,index){
            final c=candidates[index];
            final rule=c.rule;
            return CheckboxListTile(
              value:selected.contains(c.index),
              onChanged:busy||rule==null?null:(value)=>setState(() {
                if(value==true){selected.add(c.index);}else{selected.remove(c.index);}
              }),
              title:Text(c.name),
              subtitle:Column(crossAxisAlignment:CrossAxisAlignment.start,children:[
                if(rule!=null)Text(rule.actionType==RouteActionType.activity
                  ? 'Activity：${rule.packageName}/${rule.targetClass}'
                  : '${rule.urlTemplate}  →  ${rule.packageName??'系统默认'}',
                  maxLines:2,overflow:TextOverflow.ellipsis),
                for(final message in c.warnings)Text(message,style:TextStyle(color:Theme.of(context).colorScheme.error,fontSize:12)),
              ]),
              controlAffinity:ListTileControlAffinity.leading,
              isThreeLine:c.warnings.isNotEmpty,
            );
          })),
        if(candidates.isNotEmpty)Padding(padding:const EdgeInsets.all(16),child:FilledButton.icon(
          onPressed:busy?null:saveSelected,icon:const Icon(Icons.playlist_add_check),
          label:const Text('合并选中规则（不覆盖）'))),
      ]),
    );
  }
}
